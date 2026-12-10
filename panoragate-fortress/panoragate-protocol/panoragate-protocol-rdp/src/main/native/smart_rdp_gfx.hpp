#pragma once

#include <freerdp/client/rdpgfx.h>
#include <freerdp/codec/color.h>
#include <freerdp/codec/rfx.h>
#include <freerdp/settings_types.h>
#include <freerdp/pointer.h>
#include <functional>
#include <algorithm>
#include <atomic>
#include <bitset>
#include <cstdint>
#include <initializer_list>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

/* AVC420 and Planar payloads retain their wire representation. RemoteFX is
 * normalized into dirty BGRA rectangles for the same durable SMRG contract;
 * its temporary decode buffer is never an authoritative desktop/GDI surface. */
class SmartGraphicsBridge {
public:
    using Send = std::function<bool(const std::vector<uint8_t>&, uint32_t, bool)>;
    using Error = std::function<void(const std::string&)>;
    SmartGraphicsBridge(Send send, Error error) : send_(std::move(send)), error_(std::move(error)) {}

    bool attach(RdpgfxClientContext* context) {
        std::lock_guard<std::recursive_mutex> guard(mutex_);
        if (!context || (context_ && context_ != context)) return false;
        context_ = context;
        context->custom = this;
        context->OnOpen = onOpen;
        context->OnClose = onClose;
        context->CapsConfirm = capsConfirm;
        context->ResetGraphics = reset;
        context->CreateSurface = create;
        context->DeleteSurface = remove;
        context->MapSurfaceToOutput = map;
        context->MapSurfaceToScaledOutput = scaledMap;
        context->SurfaceCommand = surface;
        context->SolidFill = fill;
        context->SurfaceToSurface = copy;
        context->SurfaceToCache = cacheStore;
        context->CacheToSurface = cacheBlit;
        context->EvictCacheEntry = cacheEvict;
        context->DeleteEncodingContext = deleteContext;
        context->StartFrame = start;
        context->EndFrame = end;
        context->CacheImportReply = cacheImportReply;
        context->MapSurfaceToWindow = windowMap;
        context->MapSurfaceToScaledWindow = scaledWindowMap;
        return true;
    }
    void detach(RdpgfxClientContext* context) {
        std::lock_guard<std::recursive_mutex> guard(mutex_);
        if (context_ != context) return;
        if (context_) context_->custom = nullptr;
        context_ = nullptr;
        for (auto& item : surfaceInfo_) item.second.rfx.reset();
        std::vector<uint8_t>().swap(rfxScratch_);
    }
    bool acknowledge(uint32_t frame, uint32_t decoded) {
        std::lock_guard<std::recursive_mutex> guard(mutex_);
        if (!context_ || !context_->FrameAcknowledge) return false;
        RDPGFX_FRAME_ACKNOWLEDGE_PDU ack{};
        ack.frameId = frame;
        ack.totalFramesDecoded = decoded;
        ack.queueDepth = QUEUE_DEPTH_UNAVAILABLE;
        return context_->FrameAcknowledge(context_, &ack) == CHANNEL_RC_OK;
    }
    bool hadFrames() const { return hadFrames_.load(); }
    void desktop(uint32_t width, uint32_t height) { desktopWidth_.store(width); desktopHeight_.store(height); }
    bool localPointer(int& x, int& y) {
        const int maxX = static_cast<int>(desktopWidth_.load());
        const int maxY = static_cast<int>(desktopHeight_.load());
        x = std::max(0, std::min(x, std::max(0, maxX - 1)));
        y = std::max(0, std::min(y, std::max(0, maxY - 1)));
        return pointer(static_cast<uint32_t>(x), static_cast<uint32_t>(y));
    }
    bool pointer(uint32_t x, uint32_t y) { return emit(words({13, x, y})); }
    bool hideCursor() { return emit(words({12, 0, 0, 0, 0, 0})); }
    bool defaultCursor() {
        // A deterministic arrow also makes SYSPTR_DEFAULT visible in offline recordings.
        std::vector<uint8_t> bytes = words({12, 16, 24, 0, 0, 16 * 24 * 4});
        bytes.resize(bytes.size() + 16 * 24 * 4, 0);
        const size_t base = 24;
        for (size_t y = 0; y < 20; ++y) for (size_t x = 0; x <= y / 2 && x < 12; ++x) {
            const size_t p = base + (y * 16 + x) * 4;
            const bool edge = x == 0 || x == y / 2 || y == 19;
            bytes[p] = bytes[p + 1] = bytes[p + 2] = edge ? 0 : 255;
            bytes[p + 3] = 255;
        }
        return emit(bytes);
    }
    bool cursor(uint32_t index, uint32_t width, uint32_t height, uint32_t hotX, uint32_t hotY,
                uint32_t bpp, const BYTE* xorMask, uint32_t xorLength,
                const BYTE* andMask, uint32_t andLength) {
        if (!width || !height || width > 512 || height > 512 || hotX >= width || hotY >= height)
            return fail("Invalid RDP cursor dimensions");
        std::vector<uint8_t> bytes = words({12, width, height, hotX, hotY, width * height * 4});
        const size_t base = bytes.size();
        bytes.resize(base + static_cast<size_t>(width) * height * 4);
        if (!freerdp_image_copy_from_pointer_data(bytes.data() + base, PIXEL_FORMAT_BGRA32,
                width * 4, 0, 0, width, height, xorMask, xorLength, andMask, andLength, bpp, nullptr))
            return fail("RDP cursor conversion failed");
        std::lock_guard<std::recursive_mutex> guard(mutex_);
        if (index >= 128) return fail("RDP cursor cache index outside negotiated range");
        const auto previous = pointerCache_.find(index);
        const size_t previousBytes = previous == pointerCache_.end() ? 0 : previous->second.size();
        if (pointerCacheBytes_ - previousBytes + bytes.size() > 32U * 1024U * 1024U)
            return fail("RDP cursor cache memory limit exceeded");
        pointerCacheBytes_ = pointerCacheBytes_ - previousBytes + bytes.size();
        pointerCache_[index] = bytes;
        return emit(bytes);
    }
    bool cachedCursor(uint32_t index) {
        std::lock_guard<std::recursive_mutex> guard(mutex_);
        const auto it = pointerCache_.find(index);
        return it != pointerCache_.end() ? emit(it->second) : fail("Missing RDP cursor cache entry");
    }

private:
    static void u32(std::vector<uint8_t>& out, uint32_t value) {
        out.push_back(static_cast<uint8_t>(value >> 24)); out.push_back(static_cast<uint8_t>(value >> 16));
        out.push_back(static_cast<uint8_t>(value >> 8)); out.push_back(static_cast<uint8_t>(value));
    }
    static std::vector<uint8_t> words(std::initializer_list<uint32_t> values) {
        std::vector<uint8_t> out; out.reserve(values.size() * 4);
        for (uint32_t value : values) u32(out, value);
        return out;
    }
    static void rect(std::vector<uint8_t>& out, const RECTANGLE_16& r) {
        u32(out, r.left); u32(out, r.top); u32(out, r.right); u32(out, r.bottom);
    }
    bool emit(const std::vector<uint8_t>& out) { return send_(out, 0, false); }
    bool fail(const std::string& message) { error_(message); return false; }
    UINT result(bool value) { return value ? CHANNEL_RC_OK : ERROR_INVALID_DATA; }
    static SmartGraphicsBridge* self(RdpgfxClientContext* c) {
        return c ? static_cast<SmartGraphicsBridge*>(c->custom) : nullptr;
    }
    static UINT onOpen(RdpgfxClientContext* c, BOOL* advertise, BOOL* autoAck) {
        auto* s = self(c); if (!s) return ERROR_INVALID_DATA;
        *advertise = FALSE; *autoAck = FALSE;
        // 8.1 + AVC420 also permits RemoteFX: AVC420_ENABLED is a capability,
        // not an instruction forcing the server to use H264 for every update.
        // The viewer decodes AVC420, independent of FreeRDP's H264 build flag.
        RDPGFX_CAPSET cap{}; cap.version = RDPGFX_CAPVERSION_81; cap.length = 4;
        cap.flags = RDPGFX_CAPS_FLAG_THINCLIENT | RDPGFX_CAPS_FLAG_SMALL_CACHE | RDPGFX_CAPS_FLAG_AVC420_ENABLED;
        RDPGFX_CAPS_ADVERTISE_PDU caps{}; caps.capsSetCount = 1; caps.capsSets = &cap;
        return c->CapsAdvertise ? c->CapsAdvertise(c, &caps) : ERROR_INVALID_DATA;
    }
    static UINT onClose(RdpgfxClientContext* c) {
        if (auto* s = self(c)) s->detach(c);
        return CHANNEL_RC_OK;
    }
    static UINT capsConfirm(RdpgfxClientContext* c, const RDPGFX_CAPS_CONFIRM_PDU* p) {
        auto* s = self(c); if (!s || !p || !p->capsSet) return ERROR_INVALID_DATA;
        return s->result(p->capsSet->version == RDPGFX_CAPVERSION_81 ||
                         s->fail("RDP server selected an unsupported graphics capability version"));
    }
    static UINT reset(RdpgfxClientContext* c, const RDPGFX_RESET_GRAPHICS_PDU* p) {
        auto* s = self(c); if (!s || !p || !p->width || !p->height || p->width > 7680 || p->height > 4320)
            return ERROR_INVALID_DATA;
        std::lock_guard<std::recursive_mutex> guard(s->mutex_);
        if (!s->emit(words({1, p->width, p->height}))) return ERROR_INVALID_DATA;
        for (auto& item : s->surfaceInfo_) {
            auto& info = item.second;
            if (info.rfx && !rfx_context_reset(info.rfx.get(), info.width, info.height))
                return s->result(s->fail("RemoteFX reset failed"));
        }
        s->desktop(p->width, p->height);
        return CHANNEL_RC_OK;
    }
    static UINT create(RdpgfxClientContext* c, const RDPGFX_CREATE_SURFACE_PDU* p) {
        auto* s = self(c); if (!s || !p || !p->width || !p->height || p->width > 7680 || p->height > 4320)
            return ERROR_INVALID_DATA;
        std::lock_guard<std::recursive_mutex> guard(s->mutex_);
        if (s->context_ != c) return ERROR_INVALID_DATA;
        if (s->surfaces_.test(p->surfaceId)) return s->result(s->fail("Duplicate RDP surface creation"));
        if (!s->emit(words({2, p->surfaceId, p->width, p->height, p->pixelFormat}))) return ERROR_INVALID_DATA;
        s->surfaces_.set(p->surfaceId);
        s->surfaceInfo_.emplace(p->surfaceId, SurfaceInfo{p->width, p->height});
        return CHANNEL_RC_OK;
    }
    static UINT remove(RdpgfxClientContext* c, const RDPGFX_DELETE_SURFACE_PDU* p) {
        auto* s = self(c); if (!s || !p) return ERROR_INVALID_DATA;
        std::lock_guard<std::recursive_mutex> guard(s->mutex_);
        if (s->context_ != c) return ERROR_INVALID_DATA;
        // FreeRDP calls DeleteSurface before every CREATE, including the first
        // use of an ID. Only delete surfaces already present in the SMRG stream.
        if (!s->surfaces_.test(p->surfaceId)) return CHANNEL_RC_OK;
        if (!s->emit(words({3, p->surfaceId}))) return ERROR_INVALID_DATA;
        s->surfaces_.reset(p->surfaceId);
        s->surfaceInfo_.erase(p->surfaceId);
        return CHANNEL_RC_OK;
    }
    static UINT map(RdpgfxClientContext* c, const RDPGFX_MAP_SURFACE_TO_OUTPUT_PDU* p) {
        auto* s = self(c); return s && p ? s->result(s->emit(words({4, p->surfaceId, p->outputOriginX, p->outputOriginY, 0, 0}))) : ERROR_INVALID_DATA;
    }
    static UINT scaledMap(RdpgfxClientContext* c, const RDPGFX_MAP_SURFACE_TO_SCALED_OUTPUT_PDU* p) {
        auto* s = self(c); return s && p ? s->result(s->emit(words({4, p->surfaceId, p->outputOriginX, p->outputOriginY, p->targetWidth, p->targetHeight}))) : ERROR_INVALID_DATA;
    }
    static UINT surface(RdpgfxClientContext* c, const RDPGFX_SURFACE_COMMAND* p) {
        auto* s = self(c); if (!s || !p) return ERROR_INVALID_DATA;
        if (p->codecId == RDPGFX_CODECID_CAVIDEO) return s->result(s->remoteFx(c, *p));
        if (p->codecId != RDPGFX_CODECID_UNCOMPRESSED && p->codecId != RDPGFX_CODECID_PLANAR && p->codecId != RDPGFX_CODECID_AVC420)
            return s->result(s->fail("Unsupported RDP graphics codec: " + std::to_string(p->codecId)));
        if (p->length > 128U * 1024U * 1024U - 48 || (p->length && !p->data)) return ERROR_INVALID_DATA;
        const uint32_t format = p->format == PIXEL_FORMAT_BGRA32 ? GFX_PIXEL_FORMAT_ARGB_8888 :
                                p->format == PIXEL_FORMAT_BGRX32 ? GFX_PIXEL_FORMAT_XRGB_8888 : 0;
        if (!format) return ERROR_INVALID_DATA;
        auto out = words({5, p->surfaceId, p->codecId, p->contextId, format, p->left, p->top, p->right,
                          p->bottom, p->width, p->height, p->length});
        if (p->length) out.insert(out.end(), p->data, p->data + p->length);
        return s->result(s->emit(out));
    }
    static uint16_t le16(const uint8_t* p) {
        return static_cast<uint16_t>(p[0] | static_cast<uint16_t>(p[1]) << 8);
    }
    static uint32_t le32(const uint8_t* p) {
        return static_cast<uint32_t>(le16(p)) | static_cast<uint32_t>(le16(p + 2)) << 16;
    }
    // FreeRDP's RFX decoder asserts 16-bit rectangle/tile coordinates after
    // adding the destination origin. Check them before entering that API.
    static bool validRemoteFx(const RDPGFX_SURFACE_COMMAND& command, uint32_t surfaceWidth,
                              uint32_t surfaceHeight, bool& emptyTiles) {
        const auto* data = command.data;
        const size_t length = command.length;
        size_t offset = 0;
        bool frame = false, region = false, tileset = false, ended = false;
        emptyTiles = false;
        while (offset < length) {
            if (length - offset < 6) return false;
            const auto* block = data + offset;
            const uint16_t type = le16(block);
            const size_t bytes = le32(block + 2);
            if (bytes < 6 || bytes > length - offset) return false;
            if (type == 0xCCC2) { // TS_RFX_CHANNELS
                if (bytes < 7 || block[6] != 1 || bytes != 12 ||
                    !le16(block + 8) || !le16(block + 10) ||
                    le16(block + 8) > surfaceWidth || le16(block + 10) > surfaceHeight) return false;
            } else if (type == 0xCCC4) { // TS_RFX_FRAME_BEGIN
                if (bytes != 14 || frame || ended || le16(block + 12) != 1) return false;
                frame = true;
            } else if (type == 0xCCC5) { // TS_RFX_FRAME_END
                if (bytes != 8 || !frame || !region || !tileset || ended) return false;
                ended = true;
            } else if (type == 0xCCC6) { // TS_RFX_REGION
                if (bytes < 15 || !frame || region || tileset || ended) return false;
                const size_t count = le16(block + 9);
                if (count > 4096 || bytes != 15 + count * 8 ||
                    le16(block + 11 + count * 8) != 0xCAC1 ||
                    le16(block + 13 + count * 8) != 1) return false;
                region = true;
                for (size_t i = 0; i < count; ++i) {
                    const auto* r = block + 11 + i * 8;
                    if (!le16(r + 4) || !le16(r + 6) ||
                        static_cast<uint32_t>(le16(r)) + le16(r + 4) > command.width ||
                        static_cast<uint32_t>(le16(r + 2)) + le16(r + 6) > command.height) return false;
                }
            } else if (type == 0xCCC7) { // TS_RFX_TILESET and nested TS_RFX_TILE
                if (bytes < 22 || !frame || !region || tileset || ended ||
                    le16(block + 8) != 0xCAC2 || block[15] != 64) return false;
                tileset = true;
                const size_t quantizers = block[14], count = le16(block + 16);
                const size_t tileBytes = le32(block + 18), tileStart = 22 + quantizers * 5;
                if (!quantizers ||
                    count > ((command.width + 63) / 64) * ((command.height + 63) / 64)) return false;
                if (!count) {
                    // Windows Server 2012 can omit the unused quantizer table.
                    if (tileBytes || (bytes != 22 && bytes != tileStart)) return false;
                    emptyTiles = true;
                    offset += bytes;
                    continue;
                }
                if (tileStart > bytes || tileBytes != bytes - tileStart) return false;
                size_t tileOffset = tileStart;
                for (size_t i = 0; i < count; ++i) {
                    if (bytes - tileOffset < 19) return false;
                    const auto* tile = block + tileOffset;
                    const size_t tileLength = le32(tile + 2);
                    if (le16(tile) != 0xCAC3 || tileLength < 19 || tileLength > bytes - tileOffset ||
                        tile[6] >= quantizers || tile[7] >= quantizers || tile[8] >= quantizers ||
                        static_cast<uint32_t>(le16(tile + 9)) * 64 >= command.width ||
                        static_cast<uint32_t>(le16(tile + 11)) * 64 >= command.height ||
                        tileLength != 19U + le16(tile + 13) + le16(tile + 15) + le16(tile + 17)) return false;
                    tileOffset += tileLength;
                }
                if (tileOffset != bytes) return false;
            } else if (type != 0xCCC0 && type != 0xCCC1 && type != 0xCCC3) return false;
            offset += bytes;
        }
        return frame && ended;
    }
    bool remoteFx(RdpgfxClientContext* context, const RDPGFX_SURFACE_COMMAND& command) {
        std::lock_guard<std::recursive_mutex> guard(mutex_);
        const auto found = surfaceInfo_.find(command.surfaceId);
        if (context_ != context || found == surfaceInfo_.end()) return fail("RemoteFX update references a missing surface");
        auto& info = found->second;
        bool emptyTiles = false;
        if ((command.format != PIXEL_FORMAT_BGRA32 && command.format != PIXEL_FORMAT_BGRX32) ||
            command.right <= command.left || command.bottom <= command.top ||
            command.right > info.width || command.bottom > info.height ||
            command.width != command.right - command.left || command.height != command.bottom - command.top ||
            !command.data || !command.length || command.length > 128U * 1024U * 1024U ||
            !validRemoteFx(command, info.width, info.height, emptyTiles)) return fail("Invalid RemoteFX surface payload or region");
        if (!info.rfx) {
            size_t active = 0;
            for (const auto& item : surfaceInfo_) if (item.second.rfx) ++active;
            if (active >= 16) return fail("RemoteFX codec context limit exceeded");
            info.rfx.reset(rfx_context_new_ex(FALSE, THREADING_FLAGS_DISABLE_THREADS));
            if (!info.rfx || !rfx_context_reset(info.rfx.get(), info.width, info.height))
                return fail("RemoteFX decoder initialization failed");
        }
        // One reusable scratch buffer, not a surface cache: only rectangles
        // reported as actually decoded are copied into the audit/viewer stream.
        const size_t scratchBytes = static_cast<size_t>(info.width) * info.height * 4;
        if (scratchBytes > 128U * 1024U * 1024U) return fail("RemoteFX scratch buffer limit exceeded");
        try { rfxScratch_.resize(scratchBytes); }
        catch (const std::bad_alloc&) { return fail("RemoteFX scratch allocation failed"); }
        rfx_context_set_pixel_format(info.rfx.get(), command.format);
        REGION16 dirty;
        region16_init(&dirty);
        const auto release = [&dirty](REGION16*) { region16_uninit(&dirty); };
        std::unique_ptr<REGION16, decltype(release)> dirtyGuard(&dirty, release);
        // FreeRDP keeps the preceding tiles for an empty tileset. Parse headers
        // and frame state at a safe origin, then suppress its stale dirty pixels.
        if (!rfx_process_message(info.rfx.get(), command.data, command.length,
                emptyTiles ? 0 : command.left, emptyTiles ? 0 : command.top,
                rfxScratch_.data(), PIXEL_FORMAT_BGRA32, info.width * 4, info.height, &dirty))
            return fail("RemoteFX surface decoding failed");
        if (emptyTiles) return true;
        UINT32 count = 0;
        const auto* rectangles = region16_rects(&dirty, &count);
        for (UINT32 i = 0; i < count; ++i) {
            const auto& r = rectangles[i];
            if (r.left < command.left || r.top < command.top || r.right > command.right ||
                r.bottom > command.bottom || r.right <= r.left || r.bottom <= r.top)
                return fail("RemoteFX decoder returned an invalid update region");
        }
        for (UINT32 i = 0; i < count; ++i) {
            const auto& r = rectangles[i];
            const uint32_t width = r.right - r.left, height = r.bottom - r.top;
            auto out = words({5, command.surfaceId, RDPGFX_CODECID_UNCOMPRESSED, 0,
                GFX_PIXEL_FORMAT_XRGB_8888, r.left, r.top, r.right, r.bottom, width, height, width * height * 4});
            out.reserve(out.size() + static_cast<size_t>(width) * height * 4);
            for (uint32_t y = r.top; y < r.bottom; ++y) {
                const auto* row = rfxScratch_.data() + (static_cast<size_t>(y) * info.width + r.left) * 4;
                out.insert(out.end(), row, row + width * 4);
            }
            if (!emit(out)) return false;
        }
        return true;
    }
    static UINT fill(RdpgfxClientContext* c, const RDPGFX_SOLID_FILL_PDU* p) {
        auto* s = self(c); if (!s || !p || (p->fillRectCount && !p->fillRects)) return ERROR_INVALID_DATA;
        const uint32_t color = static_cast<uint32_t>(p->fillPixel.B) << 24 |
                static_cast<uint32_t>(p->fillPixel.G) << 16 | static_cast<uint32_t>(p->fillPixel.R) << 8 | p->fillPixel.XA;
        auto out = words({6, p->surfaceId, color, p->fillRectCount});
        for (UINT16 i = 0; i < p->fillRectCount; ++i) rect(out, p->fillRects[i]);
        return s->result(s->emit(out));
    }
    static UINT copy(RdpgfxClientContext* c, const RDPGFX_SURFACE_TO_SURFACE_PDU* p) {
        auto* s = self(c); if (!s || !p || (p->destPtsCount && !p->destPts)) return ERROR_INVALID_DATA;
        auto out = words({7, p->surfaceIdSrc, p->surfaceIdDest}); rect(out, p->rectSrc); u32(out, p->destPtsCount);
        for (UINT16 i = 0; i < p->destPtsCount; ++i) { u32(out, p->destPts[i].x); u32(out, p->destPts[i].y); }
        return s->result(s->emit(out));
    }
    static UINT cacheStore(RdpgfxClientContext* c, const RDPGFX_SURFACE_TO_CACHE_PDU* p) {
        auto* s = self(c); if (!s || !p) return ERROR_INVALID_DATA;
        auto out = words({8, p->surfaceId, p->cacheSlot}); rect(out, p->rectSrc);
        return s->result(s->emit(out));
    }
    static UINT cacheBlit(RdpgfxClientContext* c, const RDPGFX_CACHE_TO_SURFACE_PDU* p) {
        auto* s = self(c); if (!s || !p || (p->destPtsCount && !p->destPts)) return ERROR_INVALID_DATA;
        auto out = words({9, p->cacheSlot, p->surfaceId, p->destPtsCount});
        for (UINT16 i = 0; i < p->destPtsCount; ++i) { u32(out, p->destPts[i].x); u32(out, p->destPts[i].y); }
        return s->result(s->emit(out));
    }
    static UINT cacheEvict(RdpgfxClientContext* c, const RDPGFX_EVICT_CACHE_ENTRY_PDU* p) {
        auto* s = self(c); return s && p ? s->result(s->emit(words({10, p->cacheSlot}))) : ERROR_INVALID_DATA;
    }
    static UINT deleteContext(RdpgfxClientContext* c, const RDPGFX_DELETE_ENCODING_CONTEXT_PDU* p) {
        auto* s = self(c); return s && p ? s->result(s->emit(words({11, p->surfaceId, p->codecContextId}))) : ERROR_INVALID_DATA;
    }
    static UINT start(RdpgfxClientContext* c, const RDPGFX_START_FRAME_PDU* p) {
        auto* s = self(c); return s && p ? s->result(s->emit(words({14, p->frameId, p->timestamp}))) : ERROR_INVALID_DATA;
    }
    static UINT end(RdpgfxClientContext* c, const RDPGFX_END_FRAME_PDU* p) {
        auto* s = self(c); if (!s || !p) return ERROR_INVALID_DATA;
        s->hadFrames_.store(true);
        return s->result(s->send_({}, p->frameId, true));
    }
    static UINT cacheImportReply(RdpgfxClientContext* c, const RDPGFX_CACHE_IMPORT_REPLY_PDU* p) {
        auto* s = self(c); if (!s || !p) return ERROR_INVALID_DATA;
        return s->result(p->importedEntriesCount == 0 || s->fail("Persistent RDP graphics caches are disabled"));
    }
    static UINT windowMap(RdpgfxClientContext* c, const RDPGFX_MAP_SURFACE_TO_WINDOW_PDU*) {
        auto* s = self(c); return s ? s->result(s->fail("RemoteApp surface mapping is unsupported in desktop mode")) : ERROR_INVALID_DATA;
    }
    static UINT scaledWindowMap(RdpgfxClientContext* c, const RDPGFX_MAP_SURFACE_TO_SCALED_WINDOW_PDU*) {
        return windowMap(c, nullptr);
    }
    Send send_;
    Error error_;
    std::recursive_mutex mutex_;
    RdpgfxClientContext* context_ = nullptr;
    // Mirrors successful records, so RESET and channel reattachment preserve it
    // just as they preserve surfaces in the viewer and offline audit decoder.
    std::bitset<65536> surfaces_;
    struct SurfaceInfo {
        uint32_t width, height;
        std::unique_ptr<RFX_CONTEXT, decltype(&rfx_context_free)> rfx{nullptr, rfx_context_free};
    };
    std::map<uint32_t, SurfaceInfo> surfaceInfo_;
    std::vector<uint8_t> rfxScratch_;
    std::map<uint32_t, std::vector<uint8_t>> pointerCache_;
    size_t pointerCacheBytes_ = 0;
    std::atomic<bool> hadFrames_{false};
    std::atomic<uint32_t> desktopWidth_{0}, desktopHeight_{0};
};
