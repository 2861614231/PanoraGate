#include "smart_rdp_gfx.hpp"
#include <freerdp/addin.h>
#include <freerdp/client/channels.h>
#include <cstdio>
#include <stdexcept>

namespace {
unsigned acknowledgements = 0;
unsigned advertised = 0;
UINT sendAck(RdpgfxClientContext*, const RDPGFX_FRAME_ACKNOWLEDGE_PDU* p) {
    if (p->frameId != 42 || p->totalFramesDecoded != 1) return ERROR_INVALID_DATA;
    ++acknowledgements; return CHANNEL_RC_OK;
}
UINT caps(RdpgfxClientContext*, const RDPGFX_CAPS_ADVERTISE_PDU* p) {
    if (p->capsSetCount != 1 || p->capsSets[0].version != RDPGFX_CAPVERSION_81 ||
        !(p->capsSets[0].flags & RDPGFX_CAPS_FLAG_AVC420_ENABLED)) return ERROR_INVALID_DATA;
    ++advertised; return CHANNEL_RC_OK;
}
void check(bool result, const char* message) { if (!result) throw std::runtime_error(message); }
uint32_t word(const std::vector<uint8_t>& bytes, size_t index) {
    size_t p = index * 4;
    return static_cast<uint32_t>(bytes.at(p)) << 24 | static_cast<uint32_t>(bytes.at(p + 1)) << 16 |
           static_cast<uint32_t>(bytes.at(p + 2)) << 8 | bytes.at(p + 3);
}

class RemoteFxEncoder {
public:
    RemoteFxEncoder(uint32_t width, uint32_t height) : width_(width), height_(height),
        context_(rfx_context_new_ex(TRUE, THREADING_FLAGS_DISABLE_THREADS), rfx_context_free) {
        check(context_ && rfx_context_reset(context_.get(), width, height), "RemoteFX fixture encoder");
        rfx_context_set_pixel_format(context_.get(), PIXEL_FORMAT_BGRX32);
    }
    void reset() { check(rfx_context_reset(context_.get(), width_, height_), "RemoteFX encoder reset"); }
    std::vector<uint8_t> encode(const std::vector<uint8_t>& pixels, std::vector<RFX_RECT> rectangles) {
        auto stream = std::unique_ptr<wStream, void(*)(wStream*)>(Stream_New(nullptr, 65536),
            [](wStream* p) { Stream_Free(p, TRUE); });
        check(stream != nullptr && pixels.size() == static_cast<size_t>(width_) * height_ * 4,
              "RemoteFX fixture input");
        check(rfx_compose_message(context_.get(), stream.get(), rectangles.data(), rectangles.size(),
              pixels.data(), width_, height_, width_ * 4), "RemoteFX fixture compression");
        return {Stream_Buffer(stream.get()), Stream_Buffer(stream.get()) + Stream_GetPosition(stream.get())};
    }
private:
    uint32_t width_, height_;
    std::unique_ptr<RFX_CONTEXT, decltype(&rfx_context_free)> context_;
};

std::vector<uint8_t> color(uint32_t width, uint32_t height, uint8_t b, uint8_t g, uint8_t r) {
    std::vector<uint8_t> pixels(static_cast<size_t>(width) * height * 4, 255);
    for (size_t p = 0; p < pixels.size(); p += 4) { pixels[p] = b; pixels[p + 1] = g; pixels[p + 2] = r; }
    return pixels;
}

void nearColor(const std::vector<uint8_t>& record, uint8_t b, uint8_t g, uint8_t r) {
    check(word(record, 0) == 5 && word(record, 2) == 0 && word(record, 4) == GFX_PIXEL_FORMAT_XRGB_8888,
          "RemoteFX uses the existing raw-surface contract");
    check(record.size() == 48 + static_cast<size_t>(word(record, 9)) * word(record, 10) * 4,
          "RemoteFX normalized payload dimensions");
    const int expected[] = {b, g, r};
    for (size_t p = 48; p < record.size(); p += 4)
        for (size_t channel = 0; channel < 3; ++channel)
            check(std::abs(static_cast<int>(record[p + channel]) - expected[channel]) <= 8,
                  "RemoteFX decoder preserves BGR color and row stride");
}

size_t rfxBlock(const std::vector<uint8_t>& bytes, uint16_t type) {
    size_t offset = 0;
    while (offset + 6 <= bytes.size()) {
        const uint16_t found = bytes[offset] | static_cast<uint16_t>(bytes[offset + 1]) << 8;
        if (found == type) return offset;
        const size_t length = bytes[offset + 2] | static_cast<uint32_t>(bytes[offset + 3]) << 8 |
            static_cast<uint32_t>(bytes[offset + 4]) << 16 | static_cast<uint32_t>(bytes[offset + 5]) << 24;
        check(length >= 6 && length <= bytes.size() - offset, "RemoteFX fixture block length");
        offset += length;
    }
    throw std::runtime_error("RemoteFX fixture block missing");
}

void remoteFxSurfaceSizedHeader() {
    std::vector<std::vector<uint8_t>> received;
    SmartGraphicsBridge bridge([&](const std::vector<uint8_t>& bytes, uint32_t, bool) {
        received.push_back(bytes); return true;
    }, [](const std::string&) {});
    RdpgfxClientContext context{};
    check(bridge.attach(&context), "RemoteFX surface-sized channel attach");
    RDPGFX_CREATE_SURFACE_PDU create{28, 160, 100, GFX_PIXEL_FORMAT_XRGB_8888};
    check(context.CreateSurface(&context, &create) == CHANNEL_RC_OK, "RemoteFX surface-sized channel surface");
    RemoteFxEncoder encoder(160, 100);
    auto bytes = encoder.encode(color(160, 100, 47, 123, 201), {{5, 4, 7, 6}});
    RDPGFX_SURFACE_COMMAND command{};
    command.surfaceId = 28; command.codecId = RDPGFX_CODECID_CAVIDEO;
    command.format = PIXEL_FORMAT_BGRX32; command.left = 17; command.top = 11;
    command.right = 145; command.bottom = 75; command.width = 128; command.height = 64;
    command.data = bytes.data(); command.length = static_cast<UINT32>(bytes.size());
    check(context.SurfaceCommand(&context, &command) == CHANNEL_RC_OK && received.size() == 2,
          "RemoteFX channel header may describe the surface while destination is smaller");
    check(word(received.back(), 5) == 22 && word(received.back(), 6) == 15 &&
          word(received.back(), 7) == 29 && word(received.back(), 8) == 21,
          "RemoteFX surface-sized header emits only its valid small update region");
    nearColor(received.back(), 47, 123, 201);
    const auto channel = rfxBlock(bytes, 0xCCC2);
    bytes[channel + 8] = 161;
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK && received.size() == 2,
          "RemoteFX channel dimensions outside the surface remain rejected");
}

void remoteFxEmptyTileset() {
    std::vector<std::vector<uint8_t>> received;
    SmartGraphicsBridge bridge([&](const std::vector<uint8_t>& bytes, uint32_t, bool) {
        received.push_back(bytes); return true;
    }, [](const std::string&) {});
    RdpgfxClientContext context{};
    check(bridge.attach(&context), "RemoteFX empty tileset attach");
    RDPGFX_CREATE_SURFACE_PDU create{29, 160, 100, GFX_PIXEL_FORMAT_XRGB_8888};
    check(context.CreateSurface(&context, &create) == CHANNEL_RC_OK, "RemoteFX empty tileset surface");
    RemoteFxEncoder encoder(128, 64);
    auto pixels = color(128, 64, 43, 121, 207);
    const auto empty = [](std::vector<uint8_t> bytes, bool keepQuantizers) {
        const size_t block = rfxBlock(bytes, 0xCCC7);
        const size_t end = rfxBlock(bytes, 0xCCC5);
        const size_t length = 22 + (keepQuantizers ? static_cast<size_t>(bytes[block + 14]) * 5 : 0);
        bytes.erase(bytes.begin() + static_cast<ptrdiff_t>(block + length),
                    bytes.begin() + static_cast<ptrdiff_t>(end));
        for (size_t i = 0; i < 4; ++i) bytes[block + 2 + i] = static_cast<uint8_t>(length >> (i * 8));
        std::fill(bytes.begin() + static_cast<ptrdiff_t>(block + 16),
                  bytes.begin() + static_cast<ptrdiff_t>(block + 22), 0);
        return bytes;
    };
    const auto firstFrame = encoder.encode(pixels, {{0, 0, 128, 64}});
    auto bytes = empty(firstFrame, false);
    RDPGFX_SURFACE_COMMAND command{};
    command.surfaceId = 29; command.codecId = RDPGFX_CODECID_CAVIDEO;
    command.format = PIXEL_FORMAT_BGRX32; command.left = 17; command.top = 11;
    command.right = 145; command.bottom = 75; command.width = 128; command.height = 64;
    const auto submit = [&] {
        command.data = bytes.data(); command.length = static_cast<UINT32>(bytes.size());
        return context.SurfaceCommand(&context, &command);
    };
    check(submit() == CHANNEL_RC_OK && received.size() == 1,
          "RemoteFX initial empty tileset accepts headers without emitting pixels");
    const size_t end = rfxBlock(bytes, 0xCCC5);
    const size_t tiles = rfxBlock(firstFrame, 0xCCC7), firstEnd = rfxBlock(firstFrame, 0xCCC5);
    bytes.insert(bytes.begin() + static_cast<ptrdiff_t>(end),
                 firstFrame.begin() + static_cast<ptrdiff_t>(tiles),
                 firstFrame.begin() + static_cast<ptrdiff_t>(firstEnd));
    check(submit() != CHANNEL_RC_OK && received.size() == 1,
          "RemoteFX empty followed by nonempty tilesets in one frame is rejected");
    bytes = encoder.encode(pixels, {{0, 0, 128, 64}});
    check(submit() == CHANNEL_RC_OK && received.size() == 2,
          "RemoteFX headerless update follows an initial empty tileset");
    nearColor(received.back(), 43, 121, 207);
    pixels = color(128, 64, 191, 73, 29);
    for (bool keepQuantizers : {false, true}) {
        bytes = empty(encoder.encode(pixels, {{5, 4, 7, 6}}), keepQuantizers);
        check(submit() == CHANNEL_RC_OK && received.size() == 2,
              "RemoteFX empty tileset never emits cached previous tiles");
    }
    bytes = encoder.encode(pixels, {{5, 4, 7, 6}});
    check(submit() == CHANNEL_RC_OK && received.size() == 3,
          "RemoteFX valid update follows an empty tileset on the same context");
    nearColor(received.back(), 191, 73, 29);
}

void remoteFxLifecycle() {
    std::vector<std::vector<uint8_t>> received;
    std::vector<std::string> errors;
    bool accepting = true;
    SmartGraphicsBridge bridge([&](const std::vector<uint8_t>& bytes, uint32_t, bool) {
        if (!accepting) return false;
        received.push_back(bytes); return true;
    }, [&](const std::string& message) { errors.push_back(message); });
    RdpgfxClientContext context{};
    check(bridge.attach(&context), "RemoteFX attach");
    RDPGFX_CREATE_SURFACE_PDU create{27, 160, 100, GFX_PIXEL_FORMAT_XRGB_8888};
    check(context.CreateSurface(&context, &create) == CHANNEL_RC_OK, "RemoteFX surface");
    RemoteFxEncoder encoder(128, 64);
    auto pixels = color(128, 64, 43, 121, 207);
    auto bytes = encoder.encode(pixels, {{0, 0, 128, 64}});
    RDPGFX_SURFACE_COMMAND command{};
    command.surfaceId = 27; command.codecId = RDPGFX_CODECID_CAVIDEO;
    command.format = PIXEL_FORMAT_BGRX32; command.left = 17; command.top = 11;
    command.right = 145; command.bottom = 75; command.width = 128; command.height = 64;
    command.data = bytes.data(); command.length = static_cast<UINT32>(bytes.size());
    check(context.SurfaceCommand(&context, &command) == CHANNEL_RC_OK && received.size() == 2,
          "RemoteFX full update accepted");
    check(word(received.back(), 5) == 17 && word(received.back(), 6) == 11 &&
          word(received.back(), 7) == 145 && word(received.back(), 8) == 75,
          "RemoteFX destination origin is retained");
    nearColor(received.back(), 43, 121, 207);
    const auto initial = received.back();
    bytes[0] = 0;
    check(received.back() == initial, "RemoteFX normalized pixels own their callback storage");

    pixels = color(128, 64, 191, 73, 29);
    bytes = encoder.encode(pixels, {{5, 4, 7, 6}, {71, 30, 13, 9}});
    command.data = bytes.data(); command.length = static_cast<UINT32>(bytes.size());
    const size_t previous = received.size();
    check(context.SurfaceCommand(&context, &command) == CHANNEL_RC_OK && received.size() == previous + 2,
          "RemoteFX continuing stream decodes sparse rectangles without initial headers");
    check(word(received[previous], 5) == 22 && word(received[previous], 6) == 15 &&
          word(received[previous], 9) == 7 && word(received[previous], 10) == 6 &&
          word(received.back(), 5) == 88 && word(received.back(), 6) == 41,
          "RemoteFX dirty rectangles exclude unchanged pixels between tiles");
    nearColor(received[previous], 191, 73, 29);
    nearColor(received.back(), 191, 73, 29);

    RDPGFX_RESET_GRAPHICS_PDU reset{}; reset.width = 200; reset.height = 120;
    check(context.ResetGraphics(&context, &reset) == CHANNEL_RC_OK, "RemoteFX graphics reset");
    encoder.reset();
    bytes = encoder.encode(pixels, {{0, 0, 128, 64}});
    command.data = bytes.data(); command.length = static_cast<UINT32>(bytes.size());
    check(context.SurfaceCommand(&context, &command) == CHANNEL_RC_OK,
          "RemoteFX fresh headers after graphics reset");

    accepting = false;
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK,
          "RemoteFX refuses delivery when audit persistence fails");
    accepting = true;
    const size_t beforeBad = received.size();
    command.surfaceId = 99;
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK, "RemoteFX missing surface rejected");
    command.surfaceId = 27;
    command.right = 161;
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK, "RemoteFX destination outside surface rejected");
    command.right = 145;
    command.format = 0;
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK, "RemoteFX unsupported pixel format rejected");
    command.format = PIXEL_FORMAT_BGRX32;
    command.length--;
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK, "RemoteFX truncated frame rejected");
    command.length++;
    auto malformed = bytes;
    malformed[2] = 0xFF; malformed[3] = malformed[4] = malformed[5] = 0x7F;
    command.data = malformed.data();
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK, "RemoteFX invalid block size rejected");
    command.data = nullptr;
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK, "RemoteFX missing payload rejected");
    malformed = bytes;
    size_t block = rfxBlock(malformed, 0xCCC6);
    malformed[block + 11] = malformed[block + 12] = 0xFF;
    command.data = malformed.data();
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK,
          "RemoteFX malicious region coordinates rejected before codec assertions");
    malformed = bytes;
    block = rfxBlock(malformed, 0xCCC7);
    const size_t tile = block + 22 + static_cast<size_t>(malformed[block + 14]) * 5;
    malformed[tile + 9] = malformed[tile + 10] = 0xFF;
    command.data = malformed.data();
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK,
          "RemoteFX malicious tile coordinates rejected before codec assertions");
    malformed = bytes;
    malformed[tile + 6] = 255;
    command.data = malformed.data();
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK,
          "RemoteFX invalid quantizer index rejected");
    malformed = bytes;
    malformed[block + 16] = malformed[block + 17] = 255;
    command.data = malformed.data();
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK,
          "RemoteFX excessive tile allocation rejected");
    malformed = bytes;
    std::fill(malformed.begin() + static_cast<ptrdiff_t>(block + 22),
              malformed.begin() + static_cast<ptrdiff_t>(tile), 0);
    command.data = malformed.data();
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK,
          "RemoteFX invalid quantization bitstream fails decoder without emitting pixels");
    check(received.size() == beforeBad && !errors.empty(), "RemoteFX malformed commands emit no partial records");

    RDPGFX_DELETE_SURFACE_PDU remove{27};
    check(context.DeleteSurface(&context, &remove) == CHANNEL_RC_OK &&
          context.CreateSurface(&context, &create) == CHANNEL_RC_OK, "RemoteFX recreate surface clears codec state");
    encoder.reset();
    bytes = encoder.encode(pixels, {{0, 0, 128, 64}});
    command.data = bytes.data(); command.length = static_cast<UINT32>(bytes.size());
    check(context.SurfaceCommand(&context, &command) == CHANNEL_RC_OK, "RemoteFX new surface stream initializes");
    bridge.detach(&context);
    check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK, "RemoteFX detached callback rejected");
}

void surfaceLifecycle() {
    std::vector<std::vector<uint8_t>> received;
    bool accepting = true;
    SmartGraphicsBridge bridge([&](const std::vector<uint8_t>& bytes, uint32_t, bool) {
        if (!accepting) return false;
        received.push_back(bytes); return true;
    }, [](const std::string&) {});
    RdpgfxClientContext context{}, other{};
    check(bridge.attach(&context), "surface lifecycle attach");
    check(bridge.attach(&context) && !bridge.attach(&other), "attach preserves one active channel");
    RDPGFX_CREATE_SURFACE_PDU create{7, 100, 50, GFX_PIXEL_FORMAT_XRGB_8888};
    RDPGFX_DELETE_SURFACE_PDU remove{7};

    // rdpgfx_recv_create_surface_pdu in FreeRDP 3.31.1 always calls
    // DeleteSurface(id), then CreateSurface(id), even for the first CREATE.
    check(context.DeleteSurface(&context, &remove) == CHANNEL_RC_OK && received.empty(),
          "first CREATE pre-cleanup emits no unknown DELETE");
    check(context.CreateSurface(&context, &create) == CHANNEL_RC_OK && received.size() == 1 &&
          word(received.back(), 0) == 2, "first CREATE reaches the stream");
    check(context.CreateSurface(&context, &create) != CHANNEL_RC_OK && received.size() == 1,
          "unpaired duplicate CREATE cannot corrupt the stream");
    check(context.DeleteSurface(&context, &remove) == CHANNEL_RC_OK && received.size() == 2 &&
          word(received.back(), 0) == 3, "repeated CREATE deletes the existing surface first");
    check(context.CreateSurface(&context, &create) == CHANNEL_RC_OK && received.size() == 3 &&
          word(received.back(), 0) == 2, "repeated CREATE recreates the same ID");

    RDPGFX_RESET_GRAPHICS_PDU reset{}; reset.width = 200; reset.height = 100;
    check(context.ResetGraphics(&context, &reset) == CHANNEL_RC_OK && received.size() == 4,
          "RESET forwards without deleting surface inventory");
    check(context.DeleteSurface(&context, &remove) == CHANNEL_RC_OK && received.size() == 5 &&
          word(received.back(), 0) == 3, "DELETE after RESET still removes the existing surface");
    check(context.DeleteSurface(&context, &remove) == CHANNEL_RC_OK && received.size() == 5,
          "repeated DELETE is not serialized twice");
    check(context.CreateSurface(&context, &create) == CHANNEL_RC_OK && received.size() == 6,
          "CREATE after explicit DELETE succeeds");

    accepting = false;
    check(context.DeleteSurface(&context, &remove) != CHANNEL_RC_OK && received.size() == 6,
          "failed DELETE leaves the emitted surface inventory intact");
    accepting = true;
    check(context.DeleteSurface(&context, &remove) == CHANNEL_RC_OK && received.size() == 7,
          "DELETE retries after persistence refusal");
    accepting = false;
    check(context.CreateSurface(&context, &create) != CHANNEL_RC_OK && received.size() == 7,
          "failed CREATE never enters the emitted surface inventory");
    accepting = true;
    check(context.DeleteSurface(&context, &remove) == CHANNEL_RC_OK && received.size() == 7,
          "cleanup after failed CREATE emits no unknown DELETE");
    check(context.CreateSurface(&context, &create) == CHANNEL_RC_OK && received.size() == 8,
          "CREATE retries after persistence refusal");

    bridge.detach(&other);
    check(context.custom != nullptr, "unrelated detach keeps the active context");
    bridge.detach(&context);
    check(context.custom == nullptr && context.DeleteSurface(&context, &remove) != CHANNEL_RC_OK &&
          received.size() == 8, "detached callbacks cannot change the stream");
    check(bridge.attach(&other), "channel reattachment");
    check(other.DeleteSurface(&other, &remove) == CHANNEL_RC_OK && received.size() == 9 &&
          word(received.back(), 0) == 3, "reattachment preserves the viewer surface inventory");
    check(other.CreateSurface(&other, &create) == CHANNEL_RC_OK && received.size() == 10,
          "reattached channel can recreate a prior ID");
    check(other.OnClose(&other) == CHANNEL_RC_OK && other.custom == nullptr,
          "channel close detaches the context");
}
}
int main() {
    try {
        surfaceLifecycle();
        remoteFxSurfaceSizedHeader();
        remoteFxEmptyTileset();
        remoteFxLifecycle();
        check(freerdp_channels_load_static_addin_entry(RDPGFX_CHANNEL_NAME, nullptr, nullptr,
              FREERDP_ADDIN_CHANNEL_DYNAMIC) != nullptr, "RDPGFX static client addin is installed");
        std::vector<std::vector<uint8_t>> received;
        std::vector<uint32_t> frames;
        std::vector<std::string> errors;
        bool accepting = true;
        SmartGraphicsBridge bridge([&](const std::vector<uint8_t>& b, uint32_t frame, bool end) {
            if (!accepting) return false;
            if (end) frames.push_back(frame); else received.push_back(b);
            return true;
        }, [&](const std::string& e) { errors.push_back(e); });
        RdpgfxClientContext context{};
        context.CapsAdvertise = caps;
        context.FrameAcknowledge = sendAck;
        check(bridge.attach(&context), "attach");
        BOOL advertise = TRUE, autoAck = TRUE;
        check(context.OnOpen(&context, &advertise, &autoAck) == CHANNEL_RC_OK, "open");
        check(!advertise && !autoAck && advertised == 1, "restricted capabilities and manual ACK");
        RDPGFX_CREATE_SURFACE_PDU create{7, 100, 50, GFX_PIXEL_FORMAT_XRGB_8888};
        RDPGFX_DELETE_SURFACE_PDU firstCleanup{7};
        check(context.DeleteSurface(&context, &firstCleanup) == CHANNEL_RC_OK && received.empty(),
              "FreeRDP first CREATE pre-cleanup is suppressed");
        check(context.CreateSurface(&context, &create) == CHANNEL_RC_OK, "create");
        check(received.back().size() == 20 && word(received.back(), 0) == 2 && word(received.back(), 1) == 7,
              "portable create serialization");
        RDPGFX_START_FRAME_PDU start{1234, 42};
        check(context.StartFrame(&context, &start) == CHANNEL_RC_OK, "start");
        uint8_t payload[] = {1, 0, 0, 0, 0, 0, 0, 0, 100, 0, 50, 0, 20, 100, 0, 0, 0, 1, 0x65, 0x88};
        RDPGFX_SURFACE_COMMAND command{};
        command.surfaceId = 7; command.codecId = RDPGFX_CODECID_AVC420;
        command.format = PIXEL_FORMAT_BGRX32; command.right = command.width = 100;
        command.bottom = command.height = 50; command.data = payload; command.length = sizeof(payload);
        check(context.SurfaceCommand(&context, &command) == CHANNEL_RC_OK, "compressed surface");
        const auto copied = received.back();
        check(copied.size() == 48 + sizeof(payload) && word(copied, 2) == RDPGFX_CODECID_AVC420 &&
              word(copied, 11) == sizeof(payload), "surface header");
        for (size_t i = 0; i < sizeof(payload); ++i) check(copied[48 + i] == payload[i], "codec data identity");
        payload[0] = 99;
        check(received.back()[48] == 1, "callback buffer independently owned");
        RDPGFX_END_FRAME_PDU end{42};
        check(context.EndFrame(&context, &end) == CHANNEL_RC_OK && frames.size() == 1 && frames[0] == 42,
              "frame transaction");
        check(acknowledgements == 0, "no early ACK");
        check(bridge.acknowledge(42, 1) && acknowledgements == 1, "browser ACK reaches server");
        command.codecId = RDPGFX_CODECID_AVC444;
        check(context.SurfaceCommand(&context, &command) != CHANNEL_RC_OK && !errors.empty(), "unsupported codec fails");
        accepting = false;
        create.surfaceId = 8;
        check(context.CreateSurface(&context, &create) != CHANNEL_RC_OK, "audit persistence refusal propagates");
        bridge.detach(&context);
        check(!bridge.acknowledge(42, 1), "ACK after disconnect rejected");
        std::puts("RDPGFX native callback, payload and ACK checks passed");
        return 0;
    } catch (const std::exception& e) { std::fprintf(stderr, "%s\n", e.what()); return 1; }
}
