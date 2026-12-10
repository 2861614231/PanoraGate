#include <jni.h>

#include <freerdp/freerdp.h>
#include <freerdp/addin.h>
#include <freerdp/client/channels.h>
#include <freerdp/client/cliprdr.h>
#include <freerdp/client/cmdline.h>
#include <freerdp/client/disp.h>
#include <freerdp/event.h>
#include <freerdp/input.h>
#include <freerdp/settings.h>
#include <freerdp/transport_io.h>
#include <winpr/input.h>
#include <winpr/string.h>
#include <winpr/synch.h>
#include <winpr/sysinfo.h>
#include <winpr/user.h>

#ifndef _WIN32
#include <cstdio>
#include <cstdlib>
#include <dlfcn.h>
#include <pwd.h>
#include <sys/types.h>
#include <unistd.h>
#endif

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <deque>
#include <mutex>
#include <string>
#include <utility>
#include <vector>
#include "smart_rdp_gfx.hpp"

namespace {

constexpr UINT32 activationTimeoutMillis = 60'000;

enum class CommandType { Mouse, Wheel, Key, Text, Clipboard, Paste, Resize, GraphicsAck };

struct Command {
    CommandType type;
    int action = 0;
    int x = 0;
    int y = 0;
    int button = 0;
    int width = 0;
    int height = 0;
    double deltaX = 0;
    double deltaY = 0;
    bool down = false;
    bool repeat = false;
    bool paste = false;
    uint32_t frameId = 0;
    uint32_t totalFramesDecoded = 0;
    std::string code;
    std::u16string text;
};

class NativeSession;

struct SmartRdpContext {
    rdpContext context;
    NativeSession* owner;
};

struct CredentialVerificationContext {
    rdpContext context;
    bool acceptUntrustedCertificates;
};

bool ensureRuntimeHome() {
#ifdef _WIN32
    return true;
#else
    static std::once_flag once;
    static bool available = false;
    std::call_once(once, [] {
        const char* home = std::getenv("HOME");
        if (home && home[0] != '\0') {
            available = true;
            return;
        }

        long suggestedSize = sysconf(_SC_GETPW_R_SIZE_MAX);
        const size_t bufferSize = suggestedSize > 0
                ? static_cast<size_t>(suggestedSize) : static_cast<size_t>(16384);
        std::vector<char> buffer(std::max(bufferSize, static_cast<size_t>(1024)));
        passwd entry{};
        passwd* result = nullptr;
        if (getpwuid_r(geteuid(), &entry, buffer.data(), buffer.size(), &result) == 0 &&
            result && result->pw_dir && result->pw_dir[0] != '\0') {
            available = setenv("HOME", result->pw_dir, 0) == 0;
        }
    });
    return available;
#endif
}

std::string fromJString(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

std::u16string fromJString16(JNIEnv* env, jstring value) {
    if (!value) return {};
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (!chars) return {};
    const jsize length = env->GetStringLength(value);
    std::u16string result(reinterpret_cast<const char16_t*>(chars), static_cast<size_t>(length));
    env->ReleaseStringChars(value, chars);
    return result;
}

// FreeRDP 3.31的socket BIO方法表首次赋值无锁；首次成功连接前串行初始化。
BOOL connectWithRuntimeInitialization(freerdp* instance) {
    static std::mutex initializationMutex;
    static std::atomic<bool> initialized{false};
    std::unique_lock<std::mutex> guard(initializationMutex, std::defer_lock);
    if (!initialized.load(std::memory_order_acquire)) {
        guard.lock();
        if (initialized.load(std::memory_order_acquire)) guard.unlock();
    }
    const BOOL result = freerdp_connect(instance);
    if (guard.owns_lock() && result) initialized.store(true, std::memory_order_release);
    return result;
}

DWORD verifyCredentialCertificate(freerdp* instance, const char*, UINT16, const char*,
                                  const char*, const char*, const char*, DWORD) {
    auto* context = reinterpret_cast<CredentialVerificationContext*>(instance->context);
    return context->acceptUntrustedCertificates ? 2 : 0;
}

DWORD verifyCredentialChangedCertificate(freerdp* instance, const char*, UINT16, const char*,
                                         const char*, const char*, const char*, const char*,
                                         const char*, const char*, DWORD) {
    auto* context = reinterpret_cast<CredentialVerificationContext*>(instance->context);
    return context->acceptUntrustedCertificates ? 2 : 0;
}

int verifyCredentials(const std::string& host, int port, const std::string& username,
                      const std::string& password, const std::string& domain,
                      int timeoutMillis, bool acceptUntrustedCertificates) {
    if (!ensureRuntimeHome()) return -4;
    freerdp* instance = freerdp_new();
    if (!instance) return -1;
    instance->ContextSize = sizeof(CredentialVerificationContext);
    if (!freerdp_context_new(instance)) {
        freerdp_free(instance);
        return -2;
    }

    auto* context = reinterpret_cast<CredentialVerificationContext*>(instance->context);
    context->acceptUntrustedCertificates = acceptUntrustedCertificates;
    instance->VerifyCertificateEx = verifyCredentialCertificate;
    instance->VerifyChangedCertificateEx = verifyCredentialChangedCertificate;

    rdpSettings* settings = instance->context->settings;
    const bool configured =
            freerdp_settings_set_string(settings, FreeRDP_ServerHostname, host.c_str()) &&
            freerdp_settings_set_uint32(settings, FreeRDP_ServerPort,
                                        static_cast<UINT32>(port)) &&
            freerdp_settings_set_string(settings, FreeRDP_Username, username.c_str()) &&
            freerdp_settings_set_string(settings, FreeRDP_Password, password.c_str()) &&
            freerdp_settings_set_string(settings, FreeRDP_Domain,
                                        domain.empty() ? nullptr : domain.c_str()) &&
            freerdp_settings_set_bool(settings, FreeRDP_Authentication, TRUE) &&
            freerdp_settings_set_bool(settings, FreeRDP_AuthenticationOnly, TRUE) &&
            freerdp_settings_set_bool(settings, FreeRDP_RdpSecurity, FALSE) &&
            freerdp_settings_set_bool(settings, FreeRDP_NegotiateSecurityLayer, TRUE) &&
            freerdp_settings_set_bool(settings, FreeRDP_IgnoreCertificate,
                                      acceptUntrustedCertificates ? TRUE : FALSE) &&
            freerdp_settings_set_uint32(settings, FreeRDP_TcpConnectTimeout,
                                        static_cast<UINT32>(std::max(1, timeoutMillis)));

    int result = -3;
    if (configured) {
        // AuthenticationOnly intentionally makes freerdp_connect return FALSE.
        // The last-error value is the authentication result; zero means success.
        connectWithRuntimeInitialization(instance);
        result = static_cast<int>(freerdp_get_last_error(instance->context));
        freerdp_abort_connect_context(instance->context);
        freerdp_disconnect(instance);
    }

    freerdp_context_free(instance);
    freerdp_free(instance);
    return result;
}

class NativeSession {
public:
    NativeSession(JNIEnv* env, jobject callback)
        : graphics_([this](const std::vector<uint8_t>& bytes, uint32_t frame, bool end) {
              return callGraphics(bytes, frame, end);
          }, [this](const std::string& error) { reportError(error); }) {
        env->GetJavaVM(&vm_);
        callback_ = env->NewGlobalRef(callback);
        jclass callbackClass = env->GetObjectClass(callback);
        onReady_ = env->GetMethodID(callbackClass, "onNativeReady", "(II)Z");
        onGraphics_ = env->GetMethodID(callbackClass, "onNativeGraphics", "([BIZ)Z");
        onProtocol_ = env->GetMethodID(callbackClass, "onNativeProtocolPdu", "([B)Z");
        onProtocolConfig_ = env->GetMethodID(callbackClass, "onNativeProtocolConfig", "(Ljava/lang/String;)Z");
        onClipboard_ = env->GetMethodID(callbackClass, "onNativeClipboard", "(Ljava/lang/String;)V");
        onStatus_ = env->GetMethodID(callbackClass, "onNativeStatus", "(Ljava/lang/String;)V");
        onError_ = env->GetMethodID(callbackClass, "onNativeError", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(callbackClass);
        stopEvent_ = CreateEvent(nullptr, TRUE, FALSE, nullptr);
        commandEvent_ = CreateEvent(nullptr, TRUE, FALSE, nullptr);
    }

    void protocolAudit(bool enabled) { protocolAudit_ = enabled; }

    bool valid() const {
        return vm_ && callback_ && onReady_ && onGraphics_ && onProtocol_ && onProtocolConfig_ &&
               onClipboard_ && onStatus_ && onError_ && stopEvent_ && commandEvent_;
    }

    void destroy(JNIEnv* env) {
        if (callback_) env->DeleteGlobalRef(callback_);
        callback_ = nullptr;
        if (stopEvent_) CloseHandle(stopEvent_);
        if (commandEvent_) CloseHandle(commandEvent_);
        stopEvent_ = nullptr;
        commandEvent_ = nullptr;
    }

    int run(const std::string& host, int port, const std::string& username,
            const std::string& password, const std::string& domain, int width, int height,
            bool acceptUntrustedCertificates, bool clipboardEnabled, int clipboardMaxChars,
            int inputQueueCapacity, const std::string& transferDirectory,
            const std::string& transferDriveName) {
        if (!ensureRuntimeHome()) {
            reportError("HOME is not set and the current user's home directory cannot be resolved");
            return -16;
        }
        acceptUntrustedCertificates_ = acceptUntrustedCertificates;
        clipboardEnabled_ = clipboardEnabled;
        clipboardMaxChars_ = static_cast<size_t>(std::clamp(clipboardMaxChars, 1, 60000));
        inputQueueCapacity_ = static_cast<size_t>(std::clamp(inputQueueCapacity, 64, 65536));
        transferDirectory_ = transferDirectory;
        transferDriveName_ = transferDriveName.empty() ? "SmartTransfer" : transferDriveName;
        if (stopRequested_.load()) return 0;

        freerdp* instance = freerdp_new();
        if (!instance) {
            reportError("freerdp_new failed");
            return -12;
        }
        instance->ContextSize = sizeof(SmartRdpContext);
        if (!freerdp_context_new(instance)) {
            reportError("freerdp_context_new failed");
            freerdp_free(instance);
            return -13;
        }
        auto* smartContext = reinterpret_cast<SmartRdpContext*>(instance->context);
        smartContext->owner = this;
        instance->VerifyCertificateEx = verifyCertificate;
        instance->VerifyChangedCertificateEx = verifyChangedCertificate;
        receiveChannelData_ = instance->ReceiveChannelData;
        instance->ReceiveChannelData = receiveChannelData;
        instance->PreConnect = preConnect;
        instance->PostConnect = postConnect;
        instance->LoadChannels = loadChannelsCallback;

        {
            std::lock_guard<std::mutex> guard(instanceMutex_);
            instance_ = instance;
        }

        int result = 0;
        if (!configure(instance->context->settings, host, port, username, password, domain,
                       width, height)) {
            reportError("Failed to configure FreeRDP settings");
            result = -14;
        } else {
            if (protocolAudit_) {
                protocolIo_ = *freerdp_get_io_callbacks(instance->context);
                rdpTransportIo io = protocolIo_;
                io.ReadPdu = readProtocolPdu;
                if (!freerdp_set_io_callbacks(instance->context, &io)) {
                    reportError("RDP protocol audit hook failed");
                    { std::lock_guard<std::mutex> guard(instanceMutex_); instance_ = nullptr; }
                    freerdp_context_free(instance); freerdp_free(instance);
                    return -31;
                }
            }
            reportStatus("Connecting to RDP target");
            if (!connectWithRuntimeInitialization(instance)) {
                connected_ = false;
                if (!stopRequested_.load()) {
                    const UINT32 error = freerdp_get_last_error(instance->context);
                    const char* detail = freerdp_get_last_error_string(error);
                    std::string message = detail ? detail : "FreeRDP connection failed";
                    if (error == FREERDP_ERROR_CONNECT_ACTIVATION_TIMEOUT) {
                        message += " timeoutMillis=" + std::to_string(activationTimeoutMillis);
                    }
                    if (!connectionState_.empty()) message += " state=" + connectionState_;
                    reportError(message);
                    result = error == 0 ? -15 : static_cast<int>(error);
                }
            } else {
                reportStatus("RDP connection established");
                result = eventLoop(instance);
                connected_ = false;
                freerdp_disconnect(instance);
            }
        }

        {
            std::lock_guard<std::mutex> guard(instanceMutex_);
            instance_ = nullptr;
        }
        unsubscribeChannels(instance);
        freerdp_context_free(instance);
        freerdp_free(instance);
        return stopRequested_.load() ? 0 : result;
    }

    void stop() {
        stopRequested_.store(true);
        if (stopEvent_) SetEvent(stopEvent_);
        std::lock_guard<std::mutex> guard(instanceMutex_);
        if (instance_ && instance_->context) freerdp_abort_connect_context(instance_->context);
    }

    void enqueue(Command command) {
        if (stopRequested_.load()) return;
        {
            std::lock_guard<std::mutex> guard(commandMutex_);
            if (command.type == CommandType::Resize) {
                commands_.erase(std::remove_if(commands_.begin(), commands_.end(), [](const Command& item) {
                    return item.type == CommandType::Resize;
                }), commands_.end());
            }
            if (commands_.size() >= inputQueueCapacity_) {
                commandOverflow_.store(true);
                SetEvent(commandEvent_);
                return;
            }
            commands_.push_back(std::move(command));
        }
        SetEvent(commandEvent_);
    }

    bool ready(int width, int height) {
        if (graphicsReady_) return true;
        const bool accepted = callBoolean(onReady_, width, height);
        if (accepted) graphicsReady_ = true;
        return accepted;
    }


private:
    static int readProtocolPdu(rdpTransport* transport, wStream* stream) {
        auto* context = transport_get_context(transport);
        auto* owner = reinterpret_cast<SmartRdpContext*>(context)->owner;
        const int rc = owner->protocolIo_.ReadPdu(transport, stream);
        // NLA/CredSSP和TLS握手不进入记录；仅在MCS阶段起记录目标发来的完整PDU。
        if (rc > 0 && freerdp_get_state(context) >= CONNECTION_STATE_MCS_CREATE_REQUEST) {
            if (freerdp_settings_get_uint32(context->settings, FreeRDP_SelectedProtocol) == 0) {
                owner->reportError("RDP protocol audit requires TLS; legacy RDP security is unsupported");
                return -1;
            }
            if (!owner->callProtocol(Stream_Buffer(stream), static_cast<size_t>(rc))) {
                owner->reportError("RDP protocol audit rejected server PDU");
                return -1;
            }
        }
        return rc;
    }
    bool callProtocol(const BYTE* data, size_t length) {
        if (!onProtocol_ || length > 16U*1024U*1024U) return false;
        bool detach = false; JNIEnv* env = environment(detach);
        if (!env) return false;
        jbyteArray bytes = env->NewByteArray(static_cast<jsize>(length));
        if (bytes) env->SetByteArrayRegion(bytes,0,static_cast<jsize>(length),reinterpret_cast<const jbyte*>(data));
        jboolean result = JNI_FALSE;
        if (bytes && !env->ExceptionCheck()) result = env->CallBooleanMethod(callback_,onProtocol_,bytes);
        const bool failed = !bytes || env->ExceptionCheck();
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (bytes) env->DeleteLocalRef(bytes);
        if (detach) vm_->DetachCurrentThread();
        return !failed && result == JNI_TRUE;
    }
    bool callProtocolConfig(const std::string& json) {
        if (!protocolAudit_ || !onProtocolConfig_) return true;
        bool detach = false;
        JNIEnv* env = environment(detach);
        if (!env) return false;
        jstring value = env->NewStringUTF(json.c_str());
        jboolean result = JNI_FALSE;
        if (value && !env->ExceptionCheck()) result = env->CallBooleanMethod(callback_, onProtocolConfig_, value);
        const bool failed = !value || env->ExceptionCheck();
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (value) env->DeleteLocalRef(value);
        if (detach) vm_->DetachCurrentThread();
        return !failed && result == JNI_TRUE;
    }

    bool loadChannels(freerdp* instance) {
        static std::once_flag registerOnce;
        static int registration = ERROR_INTERNAL_ERROR;
        std::call_once(registerOnce, [] {
            registration = freerdp_register_addin_provider(
                    freerdp_channels_load_static_addin_entry, 0);
        });
        if (registration != CHANNEL_RC_OK) return false;
        return freerdp_client_load_addins(instance->context->channels,
                                          instance->context->settings) == TRUE;
    }

    static BOOL loadChannelsCallback(freerdp* instance) {
        if (!instance || !instance->context) return FALSE;
        auto* smartContext = reinterpret_cast<SmartRdpContext*>(instance->context);
        if (!smartContext->owner) return FALSE;
        if (smartContext->owner->loadChannels(instance)) return TRUE;
        smartContext->owner->reportError("Failed to load FreeRDP virtual channels");
        return FALSE;
    }

    bool configure(rdpSettings* settings, const std::string& host, int port,
                   const std::string& username, const std::string& password,
                   const std::string& domain, int width, int height) const {
        const bool configured = freerdp_settings_set_string(settings, FreeRDP_ServerHostname, host.c_str()) &&
               freerdp_settings_set_uint32(settings, FreeRDP_ServerPort, static_cast<UINT32>(port)) &&
               freerdp_settings_set_string(settings, FreeRDP_Username, username.c_str()) &&
               freerdp_settings_set_string(settings, FreeRDP_Password, password.c_str()) &&
               freerdp_settings_set_string(settings, FreeRDP_Domain,
                                           domain.empty() ? nullptr : domain.c_str()) &&
               freerdp_settings_set_uint32(settings, FreeRDP_DesktopWidth,
                                           static_cast<UINT32>(width)) &&
               freerdp_settings_set_uint32(settings, FreeRDP_DesktopHeight,
                                           static_cast<UINT32>(height)) &&
               freerdp_settings_set_uint32(settings, FreeRDP_ColorDepth, 32) &&
               freerdp_settings_set_uint32(settings, FreeRDP_TcpAckTimeout,
                                           activationTimeoutMillis) &&
               freerdp_settings_set_bool(settings, FreeRDP_SoftwareGdi, FALSE) &&
               freerdp_settings_set_bool(settings, FreeRDP_RdpSecurity, FALSE) &&
               freerdp_settings_set_bool(settings, FreeRDP_Authentication, TRUE) &&
               freerdp_settings_set_bool(settings, FreeRDP_NegotiateSecurityLayer, TRUE) &&
               freerdp_settings_set_bool(settings, FreeRDP_IgnoreCertificate,
                                         acceptUntrustedCertificates_ ? TRUE : FALSE) &&
               freerdp_settings_set_bool(settings, FreeRDP_SupportGraphicsPipeline, TRUE) &&
               freerdp_settings_set_bool(settings, FreeRDP_GfxH264, TRUE) &&
               freerdp_settings_set_bool(settings, FreeRDP_GfxAVC444, FALSE) &&
               freerdp_settings_set_bool(settings, FreeRDP_GfxThinClient, TRUE) &&
               freerdp_settings_set_bool(settings, FreeRDP_GfxSmallCache, TRUE) &&
               freerdp_settings_set_uint32(settings, FreeRDP_PointerCacheSize, 128) &&
               freerdp_settings_set_bool(settings, FreeRDP_RemoteFxCodec, FALSE) &&
               freerdp_settings_set_bool(settings, FreeRDP_NetworkAutoDetect, TRUE) &&
               freerdp_settings_set_bool(settings, FreeRDP_SupportDisplayControl, TRUE) &&
               freerdp_settings_set_bool(settings, FreeRDP_RedirectClipboard,
                                         clipboardEnabled_ ? TRUE : FALSE) &&
               freerdp_settings_set_uint32(
                       settings, FreeRDP_ClipboardFeatureMask,
                       clipboardEnabled_
                               ? (CLIPRDR_FLAG_LOCAL_TO_REMOTE | CLIPRDR_FLAG_REMOTE_TO_LOCAL)
                               : 0);
        if (!configured || transferDirectory_.empty()) return configured;

        const char* args[] = { transferDriveName_.c_str(), transferDirectory_.c_str() };
        RDPDR_DEVICE* drive = freerdp_device_new(RDPDR_DTYP_FILESYSTEM, 2, args);
        if (!drive) return false;
        if (!freerdp_device_collection_add(settings, drive)) {
            freerdp_device_free(drive);
            return false;
        }
        return freerdp_settings_set_bool(settings, FreeRDP_DeviceRedirection, TRUE) == TRUE;
    }

    UINT sendClientCapabilities(CliprdrClientContext* cliprdr) const {
        if (!cliprdr || !cliprdr->ClientCapabilities) return ERROR_INVALID_PARAMETER;
        CLIPRDR_GENERAL_CAPABILITY_SET general{};
        general.capabilitySetType = CB_CAPSTYPE_GENERAL;
        general.capabilitySetLength = CB_CAPSTYPE_GENERAL_LEN;
        general.version = CB_CAPS_VERSION_2;
        general.generalFlags = CB_USE_LONG_FORMAT_NAMES;
        CLIPRDR_CAPABILITIES capabilities{};
        capabilities.common.msgType = CB_CLIP_CAPS;
        capabilities.cCapabilitiesSets = 1;
        capabilities.capabilitySets = reinterpret_cast<CLIPRDR_CAPABILITY_SET*>(&general);
        return cliprdr->ClientCapabilities(cliprdr, &capabilities);
    }

    UINT sendClientFormatList(CliprdrClientContext* cliprdr) const {
        if (!cliprdr || !cliprdr->ClientFormatList) return ERROR_INVALID_PARAMETER;
        CLIPRDR_FORMAT format{};
        format.formatId = CF_UNICODETEXT;
        CLIPRDR_FORMAT_LIST list{};
        list.common.msgType = CB_FORMAT_LIST;
        list.numFormats = 1;
        list.formats = &format;
        return cliprdr->ClientFormatList(cliprdr, &list);
    }

    static UINT sendClientFormatListResponse(CliprdrClientContext* cliprdr, bool success) {
        if (!cliprdr || !cliprdr->ClientFormatListResponse) return ERROR_INVALID_PARAMETER;
        CLIPRDR_FORMAT_LIST_RESPONSE response{};
        response.common.msgType = CB_FORMAT_LIST_RESPONSE;
        response.common.msgFlags = success ? CB_RESPONSE_OK : CB_RESPONSE_FAIL;
        return cliprdr->ClientFormatListResponse(cliprdr, &response);
    }

    static UINT requestServerText(CliprdrClientContext* cliprdr, UINT32 formatId) {
        if (!cliprdr || !cliprdr->ClientFormatDataRequest) return ERROR_INVALID_PARAMETER;
        CLIPRDR_FORMAT_DATA_REQUEST request{};
        request.common.msgType = CB_FORMAT_DATA_REQUEST;
        request.requestedFormatId = formatId;
        return cliprdr->ClientFormatDataRequest(cliprdr, &request);
    }

    bool publishClipboard(const std::u16string& text, bool paste, rdpInput* input) {
        if (text.size() > clipboardMaxChars_) return true;
        CliprdrClientContext* cliprdr = nullptr;
        {
            std::lock_guard<std::mutex> guard(clipboardMutex_);
            clipboardText_ = text;
            pendingClipboardPaste_ = paste;
            cliprdr = clipboard_;
        }
        if (!cliprdr || sendClientFormatList(cliprdr) != CHANNEL_RC_OK) {
            std::lock_guard<std::mutex> guard(clipboardMutex_);
            pendingClipboardPaste_ = false;
            return !paste || sendText(input, text);
        }
        return true;
    }

    static bool sendPaste(rdpInput* input) {
        const DWORD control = GetVirtualScanCodeFromVirtualKeyCode(
                VK_LCONTROL, WINPR_KBD_TYPE_IBM_ENHANCED);
        const DWORD keyV = GetVirtualScanCodeFromVirtualKeyCode(
                VK_KEY_V, WINPR_KBD_TYPE_IBM_ENHANCED);
        return control != 0 && keyV != 0 &&
               freerdp_input_send_keyboard_event_ex(input, TRUE, FALSE, control) &&
               freerdp_input_send_keyboard_event_ex(input, TRUE, FALSE, keyV) &&
               freerdp_input_send_keyboard_event_ex(input, FALSE, FALSE, keyV) &&
               freerdp_input_send_keyboard_event_ex(input, FALSE, FALSE, control);
    }

    void queuePasteOrFallback(bool accepted) {
        Command command{accepted ? CommandType::Paste : CommandType::Text};
        {
            std::lock_guard<std::mutex> guard(clipboardMutex_);
            if (!pendingClipboardPaste_) return;
            pendingClipboardPaste_ = false;
            if (!accepted) command.text = clipboardText_;
        }
        enqueue(std::move(command));
    }

    void attachClipboard(CliprdrClientContext* cliprdr) {
        if (!cliprdr) return;
        {
            std::lock_guard<std::mutex> guard(clipboardMutex_);
            clipboard_ = cliprdr;
        }
        cliprdr->custom = this;
        cliprdr->MonitorReady = clipboardMonitorReady;
        cliprdr->ServerCapabilities = clipboardServerCapabilities;
        cliprdr->ServerFormatList = clipboardServerFormatList;
        cliprdr->ServerFormatListResponse = clipboardServerFormatListResponse;
        cliprdr->ServerFormatDataRequest = clipboardServerFormatDataRequest;
        cliprdr->ServerFormatDataResponse = clipboardServerFormatDataResponse;
        reportStatus("RDP clipboard channel connected");
    }

    void detachClipboard(CliprdrClientContext* cliprdr) {
        std::lock_guard<std::mutex> guard(clipboardMutex_);
        if (clipboard_ == cliprdr) clipboard_ = nullptr;
        if (cliprdr && cliprdr->custom == this) cliprdr->custom = nullptr;
        pendingClipboardPaste_ = false;
        pendingRemoteClipboardFormat_ = 0;
    }

    static UINT clipboardMonitorReady(CliprdrClientContext* cliprdr,
                                      const CLIPRDR_MONITOR_READY* monitorReady) {
        auto* owner = static_cast<NativeSession*>(cliprdr ? cliprdr->custom : nullptr);
        if (!owner || !monitorReady) return ERROR_INVALID_PARAMETER;
        owner->reportStatus("RDP clipboard monitor ready");
        const UINT capabilities = owner->sendClientCapabilities(cliprdr);
        if (capabilities != CHANNEL_RC_OK) {
            owner->reportChannelFailure("RDP clipboard capabilities", capabilities);
            return capabilities;
        }
        const UINT formats = owner->sendClientFormatList(cliprdr);
        if (formats != CHANNEL_RC_OK) {
            owner->reportChannelFailure("RDP clipboard initial format list", formats);
            return formats;
        }
        owner->reportStatus("RDP clipboard handshake complete");
        return CHANNEL_RC_OK;
    }

    static UINT clipboardServerCapabilities(CliprdrClientContext* cliprdr,
                                            const CLIPRDR_CAPABILITIES* capabilities) {
        auto* owner = static_cast<NativeSession*>(cliprdr ? cliprdr->custom : nullptr);
        if (!owner || !capabilities) return ERROR_INVALID_PARAMETER;
        owner->reportStatus("RDP clipboard server capabilities received");
        return CHANNEL_RC_OK;
    }

    static UINT clipboardServerFormatList(CliprdrClientContext* cliprdr,
                                          const CLIPRDR_FORMAT_LIST* list) {
        if (!cliprdr || !list) return ERROR_INVALID_PARAMETER;
        auto* owner = static_cast<NativeSession*>(cliprdr->custom);
        if (!owner) return ERROR_INVALID_PARAMETER;
        UINT32 textFormat = 0;
        for (UINT32 index = 0; index < list->numFormats; ++index) {
            if (list->formats[index].formatId == CF_UNICODETEXT) {
                textFormat = CF_UNICODETEXT;
                break;
            }
            if (textFormat == 0 && list->formats[index].formatId == CF_TEXT)
                textFormat = CF_TEXT;
            else if (textFormat == 0 && list->formats[index].formatId == CF_OEMTEXT)
                textFormat = CF_OEMTEXT;
        }
        owner->reportStatus("RDP clipboard remote format list received: formats=" +
                            std::to_string(list->numFormats) + ", textFormat=" +
                            std::to_string(textFormat));
        const UINT response = sendClientFormatListResponse(cliprdr, true);
        if (response != CHANNEL_RC_OK) {
            owner->reportChannelFailure("RDP clipboard format list response", response);
            return response;
        }
        if (textFormat == 0) {
            owner->reportStatus("RDP clipboard changed without a supported text format");
            return CHANNEL_RC_OK;
        }
        {
            std::lock_guard<std::mutex> guard(owner->clipboardMutex_);
            owner->pendingRemoteClipboardFormat_ = textFormat;
        }
        const UINT request = requestServerText(cliprdr, textFormat);
        if (request != CHANNEL_RC_OK) {
            owner->reportChannelFailure("RDP clipboard text request", request);
        } else {
            owner->reportStatus("RDP clipboard text requested: format=" +
                                std::to_string(textFormat));
        }
        return request;
    }

    static UINT clipboardServerFormatListResponse(
            CliprdrClientContext* cliprdr, const CLIPRDR_FORMAT_LIST_RESPONSE* response) {
        auto* owner = static_cast<NativeSession*>(cliprdr ? cliprdr->custom : nullptr);
        if (!owner || !response) return ERROR_INVALID_PARAMETER;
        owner->queuePasteOrFallback((response->common.msgFlags & CB_RESPONSE_FAIL) == 0);
        return CHANNEL_RC_OK;
    }

    static UINT clipboardServerFormatDataRequest(
            CliprdrClientContext* cliprdr, const CLIPRDR_FORMAT_DATA_REQUEST* request) {
        auto* owner = static_cast<NativeSession*>(cliprdr ? cliprdr->custom : nullptr);
        if (!owner || !request || !cliprdr->ClientFormatDataResponse)
            return ERROR_INVALID_PARAMETER;

        CLIPRDR_FORMAT_DATA_RESPONSE response{};
        response.common.msgType = CB_FORMAT_DATA_RESPONSE;
        if (request->requestedFormatId != CF_UNICODETEXT) {
            response.common.msgFlags = CB_RESPONSE_FAIL;
            return cliprdr->ClientFormatDataResponse(cliprdr, &response);
        }

        std::u16string text;
        {
            std::lock_guard<std::mutex> guard(owner->clipboardMutex_);
            text = owner->clipboardText_;
        }
        std::vector<BYTE> wire((text.size() + 1) * sizeof(char16_t), 0);
        for (size_t index = 0; index < text.size(); ++index) {
            const uint16_t value = static_cast<uint16_t>(text[index]);
            wire[index * 2] = static_cast<BYTE>(value & 0xff);
            wire[index * 2 + 1] = static_cast<BYTE>(value >> 8);
        }
        response.common.msgFlags = CB_RESPONSE_OK;
        response.common.dataLen = static_cast<UINT32>(wire.size());
        response.requestedFormatData = wire.data();
        return cliprdr->ClientFormatDataResponse(cliprdr, &response);
    }

    static UINT clipboardServerFormatDataResponse(
            CliprdrClientContext* cliprdr, const CLIPRDR_FORMAT_DATA_RESPONSE* response) {
        auto* owner = static_cast<NativeSession*>(cliprdr ? cliprdr->custom : nullptr);
        if (!owner || !response) return ERROR_INVALID_PARAMETER;
        UINT32 formatId = 0;
        {
            std::lock_guard<std::mutex> guard(owner->clipboardMutex_);
            formatId = owner->pendingRemoteClipboardFormat_;
            owner->pendingRemoteClipboardFormat_ = 0;
        }
        owner->reportStatus("RDP clipboard text response received: format=" +
                            std::to_string(formatId) + ", flags=" +
                            std::to_string(response->common.msgFlags) + ", bytes=" +
                            std::to_string(response->common.dataLen));
        if ((response->common.msgFlags & CB_RESPONSE_FAIL) != 0) return CHANNEL_RC_OK;
        const size_t bytes = response->common.dataLen;
        if (bytes == 0) {
            owner->callClipboard({});
            return CHANNEL_RC_OK;
        }
        if (!response->requestedFormatData) return CHANNEL_RC_OK;
        std::u16string text;
        if (formatId == CF_UNICODETEXT) {
            if ((bytes % 2) != 0 || bytes > (owner->clipboardMaxChars_ + 1) * 2)
                return CHANNEL_RC_OK;
            text.reserve(bytes / 2);
            for (size_t index = 0; index + 1 < bytes; index += 2) {
                const uint16_t value =
                        static_cast<uint16_t>(response->requestedFormatData[index]) |
                        (static_cast<uint16_t>(response->requestedFormatData[index + 1]) << 8);
                if (value == 0) break;
                text.push_back(static_cast<char16_t>(value));
            }
        } else if (formatId == CF_TEXT || formatId == CF_OEMTEXT) {
            size_t inputLength = 0;
            while (inputLength < bytes && response->requestedFormatData[inputLength] != 0)
                ++inputLength;
            if (inputLength > owner->clipboardMaxChars_ * 4) return CHANNEL_RC_OK;
#ifdef _WIN32
            const UINT codePage = formatId == CF_OEMTEXT ? CP_OEMCP : CP_ACP;
            const int wideLength = MultiByteToWideChar(
                    codePage, 0,
                    reinterpret_cast<const char*>(response->requestedFormatData),
                    static_cast<int>(inputLength), nullptr, 0);
            if (wideLength <= 0 || static_cast<size_t>(wideLength) > owner->clipboardMaxChars_)
                return CHANNEL_RC_OK;
            std::vector<WCHAR> wide(static_cast<size_t>(wideLength));
            if (MultiByteToWideChar(
                        codePage, 0,
                        reinterpret_cast<const char*>(response->requestedFormatData),
                        static_cast<int>(inputLength), wide.data(), wideLength) != wideLength)
                return CHANNEL_RC_OK;
            text.assign(reinterpret_cast<const char16_t*>(wide.data()),
                        reinterpret_cast<const char16_t*>(wide.data()) + wide.size());
#else
            if (inputLength > owner->clipboardMaxChars_) return CHANNEL_RC_OK;
            text.reserve(inputLength);
            for (size_t index = 0; index < inputLength; ++index)
                text.push_back(static_cast<char16_t>(response->requestedFormatData[index]));
#endif
        } else {
            return CHANNEL_RC_OK;
        }
        owner->callClipboard(text);
        return CHANNEL_RC_OK;
    }

    int eventLoop(freerdp* instance) {
        const uint64_t connectedAt = GetTickCount64();
        while (!stopRequested_.load() &&
               !freerdp_shall_disconnect_context(instance->context)) {
            HANDLE handles[MAXIMUM_WAIT_OBJECTS] = {};
            handles[0] = stopEvent_;
            handles[1] = commandEvent_;
            const DWORD rdpCount = freerdp_get_event_handles(
                    instance->context, handles + 2, MAXIMUM_WAIT_OBJECTS - 2);
            if (rdpCount == 0) {
                reportError("FreeRDP returned no event handles");
                return -20;
            }
            const DWORD status = WaitForMultipleObjects(
                    rdpCount + 2, handles, FALSE, 250);
            if (status == WAIT_OBJECT_0) break;
            if (status == WAIT_OBJECT_0 + 1) {
                if (!drainCommands(instance)) return -21;
            } else if (status >= WAIT_OBJECT_0 + 2 && status < WAIT_OBJECT_0 + rdpCount + 2) {
                const DWORD signaledIndex = status - (WAIT_OBJECT_0 + 2);
                const int eventResult = processFreeRdpEvents(
                        instance, handles + 2, rdpCount, signaledIndex);
                if (eventResult != 0) return eventResult;
            } else if (status != WAIT_TIMEOUT) {
                reportError("RDP event wait failed");
                return -23;
            }
            if (!graphics_.hadFrames() && GetTickCount64() - connectedAt > 30'000) {
                reportError("RDP target did not provide required RDPGFX frames");
                return -28;
            }
        }
        return 0;
    }

    int processFreeRdpEvents(freerdp* instance, const HANDLE* handles,
                             DWORD handleCount, DWORD signaledIndex) {
        rdpContext* context = instance->context;
        const HANDLE signaledHandle = handles[signaledIndex];
        const HANDLE channelQueueHandle = freerdp_channels_get_event_handle(instance);
        const HANDLE channelErrorHandle = getChannelErrorEventHandle(context);
        DWORD channelQueueIndex = handleCount;
        DWORD channelErrorIndex = handleCount;
        for (DWORD index = 0; index < handleCount; ++index) {
            if (handles[index] == channelQueueHandle) channelQueueIndex = index;
            if (handles[index] == channelErrorHandle) channelErrorIndex = index;
        }

        const char* source = "RDP transport/core event";
        if (signaledHandle == channelQueueHandle) {
            source = "virtual channel message queue";
        } else if (signaledHandle == channelErrorHandle) {
            source = "virtual channel error event";
        } else if (channelErrorIndex < handleCount && signaledIndex > channelErrorIndex) {
            source = "registered dynamic channel event";
        }

        if (!freerdp_check_fds(instance)) {
            const DWORD winprError = GetLastError();
            const UINT32 errorInfo = freerdp_error_info(instance);
            // 主动停止会中止正在等待的网络读取；只忽略明确的取消结果，保留其他真实错误。
            if (stopRequested_.load()
                    && freerdp_get_last_error(context) == FREERDP_ERROR_CONNECT_CANCELLED
                    && getChannelError(context) == CHANNEL_RC_OK
                    && (errorInfo == ERRINFO_NONE || errorInfo == ERRINFO_SUCCESS)) return 0;
            reportEventFailure(instance, "freerdp_check_fds", source, signaledIndex,
                               handleCount, channelQueueIndex, channelErrorIndex,
                               0, winprError);
            return eventFailureCode(context, -22);
        }

        const int channelResult = freerdp_channels_process_pending_messages(instance);
        if (channelResult != 1) {
            const DWORD winprError = GetLastError();
            reportEventFailure(instance, "freerdp_channels_process_pending_messages",
                               source, signaledIndex, handleCount, channelQueueIndex,
                               channelErrorIndex, channelResult, winprError);
            return eventFailureCode(context, -26);
        }

        if (!checkChannelErrorEvent(context)) {
            const DWORD winprError = GetLastError();
            reportEventFailure(instance, "checkChannelErrorEvent", source,
                               signaledIndex, handleCount, channelQueueIndex,
                               channelErrorIndex, 0, winprError);
            return eventFailureCode(context, -27);
        }
        return 0;
    }

    void reportEventFailure(freerdp* instance, const char* stage, const char* source,
                            DWORD signaledIndex, DWORD handleCount,
                            DWORD channelQueueIndex, DWORD channelErrorIndex,
                            int stageResult, DWORD winprError) {
        rdpContext* context = instance ? instance->context : nullptr;
        const UINT channelError = getChannelError(context);
        const char* channelDescription = getChannelErrorDescription(context);
        const UINT32 freerdpError = context ? freerdp_get_last_error(context) : 0;
        const UINT32 errorInfo = instance ? freerdp_error_info(instance) : ERRINFO_NONE;
        std::string message = "FreeRDP event processing failed: stage=";
        message += stage;
        message += ", source=";
        message += source;
        message += ", stageResult=" + std::to_string(stageResult);
        message += ", signaledIndex=" + std::to_string(signaledIndex);
        message += ", handleCount=" + std::to_string(handleCount);
        message += ", channelQueueIndex=" + std::to_string(channelQueueIndex);
        message += ", channelErrorIndex=" + std::to_string(channelErrorIndex);
        message += ", channelError=" + std::to_string(channelError);
        if (channelDescription && channelDescription[0] != '\0') {
            message += ", channelDescription=";
            message += channelDescription;
        }
        message += ", freerdpLastError=" + std::to_string(freerdpError);
        message += ", errorInfo=" + std::to_string(errorInfo);
        if (errorInfo != ERRINFO_NONE && errorInfo != ERRINFO_SUCCESS) {
            const char* errorInfoName = freerdp_get_error_info_name(errorInfo);
            const char* errorInfoDetail = freerdp_get_error_info_string(errorInfo);
            if (errorInfoName) message += ", errorInfoName=" + std::string(errorInfoName);
            if (errorInfoDetail) message += ", errorInfoDetail=" + std::string(errorInfoDetail);
        }
        const UINT16 lastChannelId = lastChannelId_.load();
        if (lastChannelId != 0) {
            message += ", lastChannelId=" + std::to_string(lastChannelId);
            const char* lastChannelName = instance
                    ? freerdp_channels_get_name_by_id(instance, lastChannelId) : nullptr;
            if (lastChannelName) message += ", lastChannelName=" + std::string(lastChannelName);
            message += ", lastChannelBytes=" + std::to_string(lastChannelBytes_.load());
            message += ", lastChannelTotalBytes=" +
                       std::to_string(lastChannelTotalBytes_.load());
            message += ", lastChannelFlags=" + std::to_string(lastChannelFlags_.load());
            message += ", lastChannelResult=" +
                       std::to_string(lastChannelResult_.load());
        }
        message += ", winprLastError=" + std::to_string(winprError);
        reportError(message);
        if (freerdpError != FREERDP_ERROR_SUCCESS) {
            const char* detail = freerdp_get_last_error_string(freerdpError);
            reportError(detail ? detail : "FreeRDP event processing failed");
        }
    }

    static int eventFailureCode(rdpContext* context, int fallback) {
        const UINT32 error = freerdp_get_last_error(context);
        return error == FREERDP_ERROR_SUCCESS ? fallback : static_cast<int>(error);
    }

    bool drainCommands(freerdp* instance) {
        if (commandOverflow_.exchange(false)) {
            reportError("RDP input queue limit exceeded");
            return false;
        }
        std::deque<Command> pending;
        {
            std::lock_guard<std::mutex> guard(commandMutex_);
            pending.swap(commands_);
            if (!ResetEvent(commandEvent_)) return false;
        }
        for (const Command& queued : pending) {
            Command command = queued;
            if (stopRequested_.load()) return true;
            rdpInput* input = instance->context->input;
            bool ok = true;
            switch (command.type) {
                case CommandType::Mouse:
                    ok = graphics_.localPointer(command.x, command.y) && sendMouse(input, command);
                    break;
                case CommandType::Wheel:
                    ok = graphics_.localPointer(command.x, command.y) && sendWheel(input, command);
                    break;
                case CommandType::Key:
                    ok = sendKey(input, command);
                    break;
                case CommandType::Text:
                    ok = sendText(input, command.text);
                    break;
                case CommandType::Clipboard:
                    ok = publishClipboard(command.text, command.paste, input);
                    break;
                case CommandType::Paste:
                    ok = sendPaste(input);
                    break;
                case CommandType::Resize:
                    if (!sendResize(instance->context, command.width, command.height))
                        reportStatus("RDP target rejected dynamic resolution; keeping current desktop size");
                    break;
                case CommandType::GraphicsAck:
                    ok = graphics_.acknowledge(command.frameId, command.totalFramesDecoded);
                    break;
            }
            if (!ok) return false;
        }
        return true;
    }

    bool sendResize(rdpContext* context, int width, int height) {
        if (!context || width <= 0 || height <= 0) return false;
        std::lock_guard<std::mutex> guard(displayMutex_);
        requestedWidth_ = width;
        requestedHeight_ = height;
        if (!display_ || !displayReady_ || !display_->SendMonitorLayout) return true;
        DISPLAY_CONTROL_MONITOR_LAYOUT monitor{};
        monitor.Flags = DISPLAY_CONTROL_MONITOR_PRIMARY;
        monitor.Left = 0;
        monitor.Top = 0;
        monitor.Width = std::clamp(static_cast<UINT32>(width),
                                   static_cast<UINT32>(DISPLAY_CONTROL_MIN_MONITOR_WIDTH),
                                   static_cast<UINT32>(DISPLAY_CONTROL_MAX_MONITOR_WIDTH));
        monitor.Width -= monitor.Width % 2;
        monitor.Height = std::clamp(static_cast<UINT32>(height),
                                    static_cast<UINT32>(DISPLAY_CONTROL_MIN_MONITOR_HEIGHT),
                                    static_cast<UINT32>(DISPLAY_CONTROL_MAX_MONITOR_HEIGHT));
        monitor.PhysicalWidth = std::clamp(
                static_cast<UINT32>(std::lround(monitor.Width / 75.0 * 25.4)),
                static_cast<UINT32>(DISPLAY_CONTROL_MIN_PHYSICAL_MONITOR_WIDTH),
                static_cast<UINT32>(DISPLAY_CONTROL_MAX_PHYSICAL_MONITOR_WIDTH));
        monitor.PhysicalHeight = std::clamp(
                static_cast<UINT32>(std::lround(monitor.Height / 75.0 * 25.4)),
                static_cast<UINT32>(DISPLAY_CONTROL_MIN_PHYSICAL_MONITOR_HEIGHT),
                static_cast<UINT32>(DISPLAY_CONTROL_MAX_PHYSICAL_MONITOR_HEIGHT));
        monitor.Orientation = freerdp_settings_get_uint16(
                context->settings, FreeRDP_DesktopOrientation);
        monitor.DesktopScaleFactor = freerdp_settings_get_uint32(
                context->settings, FreeRDP_DesktopScaleFactor);
        monitor.DeviceScaleFactor = freerdp_settings_get_uint32(
                context->settings, FreeRDP_DeviceScaleFactor);
        if (monitor.Orientation != ORIENTATION_LANDSCAPE &&
            monitor.Orientation != ORIENTATION_PORTRAIT &&
            monitor.Orientation != ORIENTATION_LANDSCAPE_FLIPPED &&
            monitor.Orientation != ORIENTATION_PORTRAIT_FLIPPED)
            monitor.Orientation = ORIENTATION_LANDSCAPE;
        if (monitor.DesktopScaleFactor < 100 || monitor.DesktopScaleFactor > 500)
            monitor.DesktopScaleFactor = 100;
        if (monitor.DeviceScaleFactor != 100 && monitor.DeviceScaleFactor != 140 &&
            monitor.DeviceScaleFactor != 180)
            monitor.DeviceScaleFactor = 100;
        const UINT result = display_->SendMonitorLayout(display_, 1, &monitor);
        reportStatus("RDP dynamic resolution sent: requested=" + std::to_string(width) + "x" +
                     std::to_string(height) + ", layout=" + std::to_string(monitor.Width) + "x" +
                     std::to_string(monitor.Height) + ", physical=" +
                     std::to_string(monitor.PhysicalWidth) + "x" +
                     std::to_string(monitor.PhysicalHeight) + ", desktopScale=" +
                     std::to_string(monitor.DesktopScaleFactor) + ", deviceScale=" +
                     std::to_string(monitor.DeviceScaleFactor) + ", result=" +
                     std::to_string(result));
        return result == CHANNEL_RC_OK;
    }

    static bool sendMouse(rdpInput* input, const Command& command) {
        UINT16 flags = command.action == 0 ? PTR_FLAGS_MOVE : mouseButtonFlag(command.button);
        if (command.action == 1) flags |= PTR_FLAGS_DOWN;
        return freerdp_input_send_mouse_event(input, flags,
                                              static_cast<UINT16>(std::clamp(command.x, 0, 65535)),
                                              static_cast<UINT16>(std::clamp(command.y, 0, 65535)));
    }

    static UINT16 mouseButtonFlag(int button) {
        if (button == 1) return PTR_FLAGS_BUTTON3;
        if (button == 2) return PTR_FLAGS_BUTTON2;
        return PTR_FLAGS_BUTTON1;
    }

    static bool sendWheel(rdpInput* input, const Command& command) {
        bool result = true;
        if (command.deltaY != 0) {
            UINT16 flags = PTR_FLAGS_WHEEL | wheelAmount(command.deltaY);
            if (command.deltaY > 0) flags |= PTR_FLAGS_WHEEL_NEGATIVE;
            result = freerdp_input_send_mouse_event(input, flags,
                    static_cast<UINT16>(std::clamp(command.x, 0, 65535)),
                    static_cast<UINT16>(std::clamp(command.y, 0, 65535)));
        }
        if (result && command.deltaX != 0) {
            UINT16 flags = PTR_FLAGS_HWHEEL | wheelAmount(command.deltaX);
            if (command.deltaX < 0) flags |= PTR_FLAGS_WHEEL_NEGATIVE;
            result = freerdp_input_send_mouse_event(input, flags,
                    static_cast<UINT16>(std::clamp(command.x, 0, 65535)),
                    static_cast<UINT16>(std::clamp(command.y, 0, 65535)));
        }
        return result;
    }

    static UINT16 wheelAmount(double delta) {
        return static_cast<UINT16>(std::clamp(static_cast<int>(std::lround(std::abs(delta))), 1, 255));
    }

    static bool sendKey(rdpInput* input, const Command& command) {
        const DWORD virtualKey = browserCodeToVirtualKey(command.code);
        if (virtualKey == 0) return true;
        const DWORD scanCode = GetVirtualScanCodeFromVirtualKeyCode(
                virtualKey, WINPR_KBD_TYPE_IBM_ENHANCED);
        if (scanCode == 0) return true;
        return freerdp_input_send_keyboard_event_ex(input,
                command.down ? TRUE : FALSE, command.repeat ? TRUE : FALSE, scanCode);
    }

    static bool sendText(rdpInput* input, const std::u16string& text) {
        for (char16_t character : text) {
            if (!freerdp_input_send_unicode_keyboard_event(input, 0, static_cast<UINT16>(character)) ||
                !freerdp_input_send_unicode_keyboard_event(input, KBD_FLAGS_RELEASE,
                                                           static_cast<UINT16>(character))) {
                return false;
            }
        }
        return true;
    }

    static DWORD browserCodeToVirtualKey(const std::string& code) {
        if (code.size() == 4 && code.rfind("Key", 0) == 0 && code[3] >= 'A' && code[3] <= 'Z')
            return VK_KEY_A + static_cast<DWORD>(code[3] - 'A');
        if (code.size() == 6 && code.rfind("Digit", 0) == 0 && code[5] >= '0' && code[5] <= '9')
            return VK_KEY_0 + static_cast<DWORD>(code[5] - '0');
        if (code.size() >= 2 && code[0] == 'F') {
            const int number = std::atoi(code.c_str() + 1);
            if (number >= 1 && number <= 24) return VK_F1 + static_cast<DWORD>(number - 1);
        }
        if (code.size() == 7 && code.rfind("Numpad", 0) == 0 && code[6] >= '0' && code[6] <= '9')
            return VK_NUMPAD0 + static_cast<DWORD>(code[6] - '0');
        if (code == "Escape") return VK_ESCAPE;
        if (code == "Backspace") return VK_BACK;
        if (code == "Tab") return VK_TAB;
        if (code == "Enter") return VK_RETURN;
        if (code == "Space") return VK_SPACE;
        if (code == "ShiftLeft") return VK_LSHIFT;
        if (code == "ShiftRight") return VK_RSHIFT;
        if (code == "ControlLeft") return VK_LCONTROL;
        if (code == "ControlRight") return VK_RCONTROL;
        if (code == "AltLeft") return VK_LMENU;
        if (code == "AltRight") return VK_RMENU;
        if (code == "MetaLeft") return VK_LWIN;
        if (code == "MetaRight") return VK_RWIN;
        if (code == "CapsLock") return VK_CAPITAL;
        if (code == "NumLock") return VK_NUMLOCK;
        if (code == "ScrollLock") return VK_SCROLL;
        if (code == "ArrowLeft") return VK_LEFT;
        if (code == "ArrowRight") return VK_RIGHT;
        if (code == "ArrowUp") return VK_UP;
        if (code == "ArrowDown") return VK_DOWN;
        if (code == "Insert") return VK_INSERT;
        if (code == "Delete") return VK_DELETE;
        if (code == "Home") return VK_HOME;
        if (code == "End") return VK_END;
        if (code == "PageUp") return VK_PRIOR;
        if (code == "PageDown") return VK_NEXT;
        if (code == "PrintScreen") return VK_SNAPSHOT;
        if (code == "Pause") return VK_PAUSE;
        if (code == "ContextMenu") return VK_APPS;
        if (code == "Minus") return VK_OEM_MINUS;
        if (code == "Equal") return VK_OEM_PLUS;
        if (code == "BracketLeft") return VK_OEM_4;
        if (code == "BracketRight") return VK_OEM_6;
        if (code == "Backslash") return VK_OEM_5;
        if (code == "Semicolon") return VK_OEM_1;
        if (code == "Quote") return VK_OEM_7;
        if (code == "Backquote") return VK_OEM_3;
        if (code == "Comma") return VK_OEM_COMMA;
        if (code == "Period") return VK_OEM_PERIOD;
        if (code == "Slash") return VK_OEM_2;
        if (code == "NumpadEnter") return VK_RETURN;
        if (code == "NumpadAdd") return VK_ADD;
        if (code == "NumpadSubtract") return VK_SUBTRACT;
        if (code == "NumpadMultiply") return VK_MULTIPLY;
        if (code == "NumpadDivide") return VK_DIVIDE;
        if (code == "NumpadDecimal") return VK_DECIMAL;
        return 0;
    }

    JNIEnv* environment(bool& detach) const {
        detach = false;
        JNIEnv* env = nullptr;
        if (vm_->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) == JNI_EDETACHED) {
            if (vm_->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK) return nullptr;
            detach = true;
        }
        return env;
    }

    bool callBoolean(jmethodID method, jint first, jint second) {
        bool detach = false;
        JNIEnv* env = environment(detach);
        if (!env) return false;
        const jboolean result = env->CallBooleanMethod(callback_, method, first, second);
        const bool failed = env->ExceptionCheck();
        if (failed) env->ExceptionClear();
        if (detach) vm_->DetachCurrentThread();
        return !failed && result == JNI_TRUE;
    }

    bool callGraphics(const std::vector<uint8_t>& data, uint32_t frame, bool end) {
        bool detach = false;
        JNIEnv* env = environment(detach);
        if (!env) return false;
        jbyteArray bytes = env->NewByteArray(static_cast<jsize>(data.size()));
        if (bytes && !data.empty()) env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(data.size()),
                reinterpret_cast<const jbyte*>(data.data()));
        jboolean result = JNI_FALSE;
        if (bytes && !env->ExceptionCheck()) result = env->CallBooleanMethod(callback_, onGraphics_, bytes,
                static_cast<jint>(frame), end ? JNI_TRUE : JNI_FALSE);
        const bool failed = !bytes || env->ExceptionCheck();
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (bytes) env->DeleteLocalRef(bytes);
        if (detach) vm_->DetachCurrentThread();
        return !failed && result == JNI_TRUE;
    }

    void callText(jmethodID method, const std::string& message) const {
        bool detach = false;
        JNIEnv* env = environment(detach);
        if (!env) return;
        jstring text = env->NewStringUTF(message.c_str());
        if (text) env->CallVoidMethod(callback_, method, text);
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (text) env->DeleteLocalRef(text);
        if (detach) vm_->DetachCurrentThread();
    }

    void callClipboard(const std::u16string& value) const {
        bool detach = false;
        JNIEnv* env = environment(detach);
        if (!env) return;
        jstring text = env->NewString(reinterpret_cast<const jchar*>(value.data()),
                                      static_cast<jsize>(value.size()));
        if (text) env->CallVoidMethod(callback_, onClipboard_, text);
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (text) env->DeleteLocalRef(text);
        if (detach) vm_->DetachCurrentThread();
    }

    void reportStatus(const std::string& message) const { callText(onStatus_, message); }
    void reportError(const std::string& message) const { callText(onError_, message); }
    void reportChannelFailure(const char* operation, UINT result) const {
        std::string message = operation ? operation : "RDP virtual channel operation";
        message += " failed: code=" + std::to_string(result);
        reportError(message);
    }

    static BOOL receiveChannelData(freerdp* instance, UINT16 channelId, const BYTE* data,
                                   size_t size, UINT32 flags, size_t totalSize) {
        if (!instance || !instance->context) return FALSE;
        auto* smartContext = reinterpret_cast<SmartRdpContext*>(instance->context);
        NativeSession* owner = smartContext->owner;
        if (!owner || !owner->receiveChannelData_) return FALSE;
        if (owner->protocolAudit_ && !owner->protocolConfigRecorded_.load()) {
            const char* name = freerdp_channels_get_name_by_id(instance, channelId);
            if (name && std::strcmp(name, "drdynvc") == 0) {
                const std::string config = "{\"drdynvcStaticChannelId\":" + std::to_string(channelId) + "}";
                if (!owner->callProtocolConfig(config)) {
                    owner->reportError("Cannot persist RDP dynamic-channel audit metadata");
                    return FALSE;
                }
                owner->protocolConfigRecorded_.store(true);
            }
        }
        owner->lastChannelId_.store(channelId);
        owner->lastChannelBytes_.store(size);
        owner->lastChannelTotalBytes_.store(totalSize);
        owner->lastChannelFlags_.store(flags);
        const BOOL result = owner->receiveChannelData_(
                instance, channelId, data, size, flags, totalSize);
        owner->lastChannelResult_.store(result ? 1 : 0);
        if (!result) {
            const char* name = freerdp_channels_get_name_by_id(instance, channelId);
            std::string message = "RDP static channel data rejected: id=" +
                                  std::to_string(channelId);
            if (name) message += ", name=" + std::string(name);
            message += ", bytes=" + std::to_string(size);
            message += ", totalBytes=" + std::to_string(totalSize);
            message += ", flags=" + std::to_string(flags);
            owner->reportError(message);
        }
        return result;
    }

    static void channelConnected(void* context, const ChannelConnectedEventArgs* event) {
        auto* smartContext = reinterpret_cast<SmartRdpContext*>(context);
        if (!smartContext || !smartContext->owner || !event || !event->name) return;
        smartContext->owner->reportStatus(
                std::string("RDP channel connected: ") + event->name);
        if (std::strcmp(event->name, CLIPRDR_SVC_CHANNEL_NAME) == 0)
            smartContext->owner->attachClipboard(
                    static_cast<CliprdrClientContext*>(event->pInterface));
        else if (std::strcmp(event->name, DISP_DVC_CHANNEL_NAME) == 0)
            smartContext->owner->attachDisplay(
                    static_cast<DispClientContext*>(event->pInterface));
        else if (std::strcmp(event->name, RDPGFX_DVC_CHANNEL_NAME) == 0) {
            if (!smartContext->owner->graphics_.attach(static_cast<RdpgfxClientContext*>(event->pInterface)))
                smartContext->owner->reportError("Cannot attach RDPGFX forwarding callbacks");
        }
    }

    static void channelDisconnected(void* context, const ChannelDisconnectedEventArgs* event) {
        auto* smartContext = reinterpret_cast<SmartRdpContext*>(context);
        if (!smartContext || !smartContext->owner || !event || !event->name) return;
        smartContext->owner->reportStatus(
                std::string("RDP channel disconnected: ") + event->name);
        if (std::strcmp(event->name, CLIPRDR_SVC_CHANNEL_NAME) == 0)
            smartContext->owner->detachClipboard(
                    static_cast<CliprdrClientContext*>(event->pInterface));
        else if (std::strcmp(event->name, DISP_DVC_CHANNEL_NAME) == 0)
            smartContext->owner->detachDisplay(
                    static_cast<DispClientContext*>(event->pInterface));
        else if (std::strcmp(event->name, RDPGFX_DVC_CHANNEL_NAME) == 0)
            smartContext->owner->graphics_.detach(static_cast<RdpgfxClientContext*>(event->pInterface));
    }

    static void connectionStateChanged(void* context, const StateChangedEventArgs* event) {
        auto* smartContext = reinterpret_cast<SmartRdpContext*>(context);
        if (!smartContext || !smartContext->owner || !event) return;
        auto* owner = smartContext->owner;
        const char* state = freerdp_state_string(event->newState);
        if (event->newState != CONNECTION_STATE_INITIAL) owner->connectionState_ = state;
        owner->reportStatus(std::string("RDP connection state: ") + state);
    }

    static BOOL preConnect(freerdp* instance) {
        auto* owner = reinterpret_cast<SmartRdpContext*>(instance->context)->owner;
        if (PubSub_SubscribeChannelConnected(instance->context->pubSub, channelConnected) < 0)
            return FALSE;
        owner->channelConnectedSubscribed_ = true;
        if (PubSub_SubscribeChannelDisconnected(instance->context->pubSub, channelDisconnected) < 0) {
            PubSub_UnsubscribeChannelConnected(instance->context->pubSub, channelConnected);
            owner->channelConnectedSubscribed_ = false;
            return FALSE;
        }
        owner->channelDisconnectedSubscribed_ = true;
        if (PubSub_SubscribeStateChanged(instance->context->pubSub, connectionStateChanged) < 0)
            return FALSE;
        owner->connectionStateSubscribed_ = true;
        return TRUE;
    }

    void unsubscribeChannels(freerdp* instance) {
        if (!instance || !instance->context || !instance->context->pubSub) return;
        if (connectionStateSubscribed_) {
            PubSub_UnsubscribeStateChanged(instance->context->pubSub, connectionStateChanged);
            connectionStateSubscribed_ = false;
        }
        if (channelConnectedSubscribed_) {
            PubSub_UnsubscribeChannelConnected(instance->context->pubSub, channelConnected);
            channelConnectedSubscribed_ = false;
        }
        if (channelDisconnectedSubscribed_) {
            PubSub_UnsubscribeChannelDisconnected(instance->context->pubSub, channelDisconnected);
            channelDisconnectedSubscribed_ = false;
        }
        CliprdrClientContext* cliprdr = nullptr;
        {
            std::lock_guard<std::mutex> guard(clipboardMutex_);
            cliprdr = clipboard_;
        }
        detachClipboard(cliprdr);
        DispClientContext* display = nullptr;
        {
            std::lock_guard<std::mutex> guard(displayMutex_);
            display = display_;
        }
        detachDisplay(display);
    }

    void attachDisplay(DispClientContext* display) {
        if (!display) return;
        std::lock_guard<std::mutex> guard(displayMutex_);
        display_ = display;
        displayReady_ = false;
        display_->custom = this;
        display_->DisplayControlCaps = displayCapabilities;
    }

    void detachDisplay(DispClientContext* display) {
        if (!display) return;
        std::lock_guard<std::mutex> guard(displayMutex_);
        if (display_ != display) return;
        display_->custom = nullptr;
        display_->DisplayControlCaps = nullptr;
        display_ = nullptr;
        displayReady_ = false;
    }

    static UINT displayCapabilities(DispClientContext* display, UINT32 maxNumMonitors,
                                    UINT32 maxMonitorAreaFactorA,
                                    UINT32 maxMonitorAreaFactorB) {
        if (!display || !display->custom) return CHANNEL_RC_OK;
        auto* owner = static_cast<NativeSession*>(display->custom);
        int width = 0;
        int height = 0;
        {
            std::lock_guard<std::mutex> guard(owner->displayMutex_);
            if (owner->display_ != display) return CHANNEL_RC_OK;
            owner->displayReady_ = true;
            width = owner->requestedWidth_;
            height = owner->requestedHeight_;
        }
        owner->reportStatus("RDP display capabilities received: maxMonitors=" +
                            std::to_string(maxNumMonitors) + ", areaFactors=" +
                            std::to_string(maxMonitorAreaFactorA) + "x" +
                            std::to_string(maxMonitorAreaFactorB));
        if (width > 0 && height > 0) {
            Command command{CommandType::Resize};
            command.width = width;
            command.height = height;
            owner->enqueue(std::move(command));
        }
        return CHANNEL_RC_OK;
    }

    static BOOL postConnect(freerdp* instance) {
        auto* owner = reinterpret_cast<SmartRdpContext*>(instance->context)->owner;
        owner->graphics_.desktop(freerdp_settings_get_uint32(instance->context->settings, FreeRDP_DesktopWidth),
                                 freerdp_settings_get_uint32(instance->context->settings, FreeRDP_DesktopHeight));
        auto* pointer = instance->context->update->pointer;
        pointer->PointerPosition = pointerPosition;
        pointer->PointerSystem = pointerSystem;
        pointer->PointerColor = pointerColor;
        pointer->PointerNew = pointerNew;
        pointer->PointerCached = pointerCached;
        pointer->PointerLarge = pointerLarge;
        owner->connected_ = true;
        return owner->ready(static_cast<int>(freerdp_settings_get_uint32(instance->context->settings, FreeRDP_DesktopWidth)),
                             static_cast<int>(freerdp_settings_get_uint32(instance->context->settings, FreeRDP_DesktopHeight))) ? TRUE : FALSE;
    }

    static NativeSession* pointerOwner(rdpContext* context) {
        return context ? reinterpret_cast<SmartRdpContext*>(context)->owner : nullptr;
    }
    static BOOL pointerPosition(rdpContext* c, const POINTER_POSITION_UPDATE* p) {
        auto* owner = pointerOwner(c); return owner && p && owner->graphics_.pointer(p->xPos, p->yPos);
    }
    static BOOL pointerSystem(rdpContext* c, const POINTER_SYSTEM_UPDATE* p) {
        auto* owner = pointerOwner(c); if (!owner || !p) return FALSE;
        return p->type == SYSPTR_NULL ? owner->graphics_.hideCursor() : owner->graphics_.defaultCursor();
    }
    static BOOL pointerColor(rdpContext* c, const POINTER_COLOR_UPDATE* p) {
        auto* owner = pointerOwner(c); return owner && p && owner->graphics_.cursor(p->cacheIndex,
                p->width, p->height, p->hotSpotX, p->hotSpotY, 24, p->xorMaskData, p->lengthXorMask,
                p->andMaskData, p->lengthAndMask);
    }
    static BOOL pointerNew(rdpContext* c, const POINTER_NEW_UPDATE* p) {
        auto* owner = pointerOwner(c); if (!owner || !p) return FALSE;
        const auto& a = p->colorPtrAttr;
        return owner->graphics_.cursor(a.cacheIndex, a.width, a.height, a.hotSpotX, a.hotSpotY,
                p->xorBpp, a.xorMaskData, a.lengthXorMask, a.andMaskData, a.lengthAndMask);
    }
    static BOOL pointerLarge(rdpContext* c, const POINTER_LARGE_UPDATE* p) {
        auto* owner = pointerOwner(c); return owner && p && owner->graphics_.cursor(p->cacheIndex,
                p->width, p->height, p->hotSpotX, p->hotSpotY, p->xorBpp, p->xorMaskData, p->lengthXorMask,
                p->andMaskData, p->lengthAndMask);
    }
    static BOOL pointerCached(rdpContext* c, const POINTER_CACHED_UPDATE* p) {
        auto* owner = pointerOwner(c); return owner && p && owner->graphics_.cachedCursor(p->cacheIndex);
    }

    static DWORD verifyCertificate(freerdp* instance, const char*, UINT16, const char*,
                                   const char*, const char*, const char*, DWORD) {
        auto* owner = reinterpret_cast<SmartRdpContext*>(instance->context)->owner;
        return owner->acceptUntrustedCertificates_ ? 2 : 0;
    }

    static DWORD verifyChangedCertificate(freerdp* instance, const char*, UINT16, const char*,
                                          const char*, const char*, const char*, const char*,
                                          const char*, const char*, DWORD) {
        auto* owner = reinterpret_cast<SmartRdpContext*>(instance->context)->owner;
        return owner->acceptUntrustedCertificates_ ? 2 : 0;
    }

    bool acceptUntrustedCertificates_ = false;
    JavaVM* vm_ = nullptr;
    jobject callback_ = nullptr;
    jmethodID onReady_ = nullptr;
    jmethodID onGraphics_ = nullptr;
    jmethodID onProtocol_ = nullptr;
    jmethodID onProtocolConfig_ = nullptr;
    bool protocolAudit_ = false;
    std::atomic<bool> protocolConfigRecorded_{false};
    rdpTransportIo protocolIo_{};
    jmethodID onClipboard_ = nullptr;
    jmethodID onStatus_ = nullptr;
    jmethodID onError_ = nullptr;
    HANDLE stopEvent_ = nullptr;
    HANDLE commandEvent_ = nullptr;
    mutable std::mutex instanceMutex_;
    freerdp* instance_ = nullptr;
    std::mutex commandMutex_;
    std::deque<Command> commands_;
    std::atomic<bool> commandOverflow_{false};
    size_t inputQueueCapacity_ = 1024;
    std::atomic<bool> stopRequested_{false};
    bool connected_ = false;
    bool graphicsReady_ = false;
    SmartGraphicsBridge graphics_;
    bool clipboardEnabled_ = false;
    std::string transferDirectory_;
    std::string transferDriveName_ = "SmartTransfer";
    bool channelConnectedSubscribed_ = false;
    bool channelDisconnectedSubscribed_ = false;
    bool connectionStateSubscribed_ = false;
    std::string connectionState_;
    pReceiveChannelData receiveChannelData_ = nullptr;
    std::atomic<UINT16> lastChannelId_{0};
    std::atomic<size_t> lastChannelBytes_{0};
    std::atomic<size_t> lastChannelTotalBytes_{0};
    std::atomic<UINT32> lastChannelFlags_{0};
    std::atomic<int> lastChannelResult_{1};
    size_t clipboardMaxChars_ = 16384;
    std::mutex clipboardMutex_;
    CliprdrClientContext* clipboard_ = nullptr;
    std::u16string clipboardText_;
    bool pendingClipboardPaste_ = false;
    UINT32 pendingRemoteClipboardFormat_ = 0;
    std::mutex displayMutex_;
    DispClientContext* display_ = nullptr;
    bool displayReady_ = false;
    int requestedWidth_ = 0;
    int requestedHeight_ = 0;
};

NativeSession* session(jlong handle) {
    return reinterpret_cast<NativeSession*>(static_cast<intptr_t>(handle));
}

#ifdef __linux__
// NLA/CredSSP 走 NTLM，NTLM 需要 MD4。OpenSSL 3.x 把 MD4 收进了 legacy provider，
// 而 provider 模块的搜索路径是编译期写死的：随包分发的 libcrypto.so.3 构建于 Ubuntu，
// 路径指向 /usr/lib/<triple>/ossl-modules，openEuler/麒麟/UOS 等系统上并不存在该目录，
// 于是「有 libcrypto 却拿不到 MD4」，NLA 在握手阶段就失败（表现为
// winpr_Digest_Init_Internal: Failed to initialize digest md4 + SEC_E_NO_CREDENTIALS）。
//
// 这里在首次连服务器前显式激活 provider：default 负责 RAND/DRBG 与 TLS 摘要，
// legacy 负责 MD4。模块由 JAR 随原生库一起解压到同一目录（legacy.so），
// 用「原生库所在目录 + 绝对路径」装载，因此目标机无需安装任何东西。
//
// ★顺序不能反：必须先激活 default，再装 legacy。
// OpenSSL 3.x 里，只要往默认 library context 显式加载过任意一个 provider，
// 内建的 default provider 就不再作为兜底自动生效，之后第一次 RAND_bytes() 会以
//   error:12000090:random number generator::unable to fetch drbg
// 失败。而 WinPR 的 UuidCreate() -> winpr_RAND() 正是靠 RAND_bytes()，
// 于 freerdp_settings_new() 里 `UuidCreate(&corrId) != RPC_S_OK` 立即 goto out_fail，
// 连锁导致 rdp_new()/freerdp_context_new() 失败，JNI 返回 -2
// （对外表现为「无法初始化 RDP 凭据验证上下文」）。
// 即：只装 legacy 能修好 MD4，却会把整个 RDP 上下文创建打挂。
// 同理，这里不调用 OSSL_PROVIDER_set_default_search_path()：改用绝对路径后它已无必要，
// 而且改动进程级 provider 搜索路径会影响同进程里其它 OpenSSL 使用者。
// 用 dlopen/dlsym 取符号而不是链接 OpenSSL，是为了不给 JNI 增加新的链接依赖。
static void ensureOpenSslLegacyProvider() {
    static std::once_flag once;
    std::call_once(once, [] {
        Dl_info info{};
        if (dladdr(reinterpret_cast<void*>(&ensureOpenSslLegacyProvider), &info) == 0 ||
            info.dli_fname == nullptr) {
            std::fprintf(stderr,
                    "[smart-rdp] 无法定位原生库目录，OpenSSL legacy provider 未激活，"
                    "NLA/CredSSP 登录可能失败\n");
            return;
        }
        const std::string self(info.dli_fname);
        const std::size_t slash = self.find_last_of('/');
        const std::string directory =
                (slash == std::string::npos) ? std::string(".") : self.substr(0, slash);

        using LoadProviderFn = void* (*)(void*, const char*);
        auto loadProvider = reinterpret_cast<LoadProviderFn>(
                dlsym(RTLD_DEFAULT, "OSSL_PROVIDER_load"));
        if (loadProvider == nullptr) {
            // 原生库按绝对路径加载，未必进入全局符号表；按同目录绝对路径再取一次，
            // 确保拿到的是 FreeRDP 实际在用的那份 libcrypto，而不是系统上另一份。
            const std::string local = directory + "/libcrypto.so.3";
            void* crypto = dlopen(local.c_str(), RTLD_NOW | RTLD_GLOBAL);
            if (crypto == nullptr) {
                crypto = dlopen("libcrypto.so.3", RTLD_NOW | RTLD_GLOBAL);
            }
            if (crypto != nullptr) {
                loadProvider = reinterpret_cast<LoadProviderFn>(
                        dlsym(crypto, "OSSL_PROVIDER_load"));
            }
        }
        if (loadProvider == nullptr) {
            std::fprintf(stderr,
                    "[smart-rdp] 取不到 OSSL_PROVIDER_load，OpenSSL legacy provider 未激活，"
                    "NLA/CredSSP 登录可能失败\n");
            return;
        }

        // 1) 永远先激活 default provider（RAND/DRBG、SHA/AES）。顺序见上面的说明。
        if (loadProvider(nullptr, "default") == nullptr) {
            std::fprintf(stderr,
                    "[smart-rdp] OpenSSL default provider 不可用，RDP 上下文初始化可能以 -2 失败\n");
        }

        // 2) 再装 legacy（MD4）。优先用原生库同目录的绝对路径；随包模块缺失时
        //    退回按名字查找系统模块（例如运维自行安装了 openssl 的 ossl-modules）。
        const std::string legacy = directory + "/legacy.so";
        if (loadProvider(nullptr, legacy.c_str()) == nullptr &&
            loadProvider(nullptr, "legacy") == nullptr) {
            std::fprintf(stderr,
                    "[smart-rdp] OpenSSL legacy provider 加载失败（查找路径 %s），"
                    "NLA/CredSSP 登录将失败；请确认该模块已随 Linux 原生库一同打包\n",
                    legacy.c_str());
        }
    });
}
#endif

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeVersion(JNIEnv* env, jclass) {
    return env->NewStringUTF(freerdp_get_version_string());
}

JNIEXPORT jint JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeGraphicsAbi(JNIEnv*, jclass) {
    return freerdp_channels_load_static_addin_entry(RDPGFX_CHANNEL_NAME, nullptr, nullptr,
                                                   FREERDP_ADDIN_CHANNEL_DYNAMIC) ? 2 : 0;
}

JNIEXPORT jint JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeProtocolReplayAbi(JNIEnv*, jclass) {
    // PanoraGate ABI also guarantees that both JNI entry points enforce certificate policy.
    return 2;
}

JNIEXPORT void JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeGraphicsAck(
        JNIEnv*, jclass, jlong handle, jint frameId, jint totalFramesDecoded) {
    if (NativeSession* value = session(handle)) {
        Command command{CommandType::GraphicsAck};
        command.frameId = static_cast<uint32_t>(frameId);
        command.totalFramesDecoded = static_cast<uint32_t>(totalFramesDecoded);
        value->enqueue(std::move(command));
    }
}

JNIEXPORT jint JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeVerifyCredentials(
        JNIEnv* env, jclass, jstring host, jint port, jstring username, jstring password,
        jstring domain, jint timeoutMillis, jboolean acceptUntrustedCertificates) {
#ifdef __linux__
    ensureOpenSslLegacyProvider();
#endif
    std::string passwordValue = fromJString(env, password);
    const int result = verifyCredentials(
            fromJString(env, host), port, fromJString(env, username), passwordValue,
            fromJString(env, domain), timeoutMillis, acceptUntrustedCertificates == JNI_TRUE);
    std::fill(passwordValue.begin(), passwordValue.end(), '\0');
    return result;
}

JNIEXPORT jlong JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeCreate(JNIEnv* env, jclass,
                                                                     jobject callback) {
#ifdef __linux__
    ensureOpenSslLegacyProvider();
#endif
    if (!callback) return 0;
    auto* value = new NativeSession(env, callback);
    if (!value->valid() || env->ExceptionCheck()) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        value->destroy(env);
        delete value;
        return 0;
    }
    return static_cast<jlong>(reinterpret_cast<intptr_t>(value));
}

JNIEXPORT jint JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeRun(
        JNIEnv* env, jclass, jlong handle, jstring host, jint port, jstring username,
        jstring password, jstring domain, jint width, jint height,
        jboolean acceptUntrustedCertificates, jboolean clipboardEnabled, jint clipboardMaxChars,
        jint inputQueueCapacity, jstring transferDirectory, jstring transferDriveName) {
    NativeSession* value = session(handle);
    if (!value) return -1;
    std::string passwordValue = fromJString(env, password);
    const int result = value->run(fromJString(env, host), port, fromJString(env, username),
                                  passwordValue, fromJString(env, domain), width, height,
                                   acceptUntrustedCertificates == JNI_TRUE,
                                   clipboardEnabled == JNI_TRUE, clipboardMaxChars,
                                   inputQueueCapacity,
                                   fromJString(env, transferDirectory), fromJString(env, transferDriveName));
    std::fill(passwordValue.begin(), passwordValue.end(), '\0');
    return result;
}

JNIEXPORT void JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeProtocolAudit(JNIEnv*, jclass, jlong handle, jboolean enabled) {
    if (session(handle)) session(handle)->protocolAudit(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeStop(JNIEnv*, jclass, jlong handle) {
    if (NativeSession* value = session(handle)) value->stop();
}

JNIEXPORT void JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeDestroy(JNIEnv* env, jclass,
                                                                      jlong handle) {
    if (NativeSession* value = session(handle)) {
        value->destroy(env);
        delete value;
    }
}

JNIEXPORT void JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeMouse(
        JNIEnv*, jclass, jlong handle, jint action, jint x, jint y, jint button) {
    if (NativeSession* value = session(handle)) {
        Command command{CommandType::Mouse};
        command.action = action;
        command.x = x;
        command.y = y;
        command.button = button;
        value->enqueue(std::move(command));
    }
}

JNIEXPORT void JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeWheel(
        JNIEnv*, jclass, jlong handle, jint x, jint y, jdouble deltaX, jdouble deltaY) {
    if (NativeSession* value = session(handle)) {
        Command command{CommandType::Wheel};
        command.x = x;
        command.y = y;
        command.deltaX = deltaX;
        command.deltaY = deltaY;
        value->enqueue(std::move(command));
    }
}

JNIEXPORT void JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeKey(
        JNIEnv* env, jclass, jlong handle, jboolean down, jboolean repeat, jstring code) {
    if (NativeSession* value = session(handle)) {
        Command command{CommandType::Key};
        command.down = down == JNI_TRUE;
        command.repeat = repeat == JNI_TRUE;
        command.code = fromJString(env, code);
        value->enqueue(std::move(command));
    }
}

JNIEXPORT void JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeText(
        JNIEnv* env, jclass, jlong handle, jstring text) {
    if (NativeSession* value = session(handle)) {
        Command command{CommandType::Text};
        command.text = fromJString16(env, text);
        value->enqueue(std::move(command));
    }
}

JNIEXPORT void JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeClipboard(
        JNIEnv* env, jclass, jlong handle, jstring text, jboolean paste) {
    if (NativeSession* value = session(handle)) {
        Command command{CommandType::Clipboard};
        command.text = fromJString16(env, text);
        command.paste = paste == JNI_TRUE;
        value->enqueue(std::move(command));
    }
}

JNIEXPORT void JNICALL
Java_com_monitoring_fortress_protocol_rdp_FreeRdpNative_nativeResize(
        JNIEnv*, jclass, jlong handle, jint width, jint height) {
    if (NativeSession* value = session(handle)) {
        Command command{CommandType::Resize};
        command.width = width;
        command.height = height;
        value->enqueue(std::move(command));
    }
}

} // extern "C"
