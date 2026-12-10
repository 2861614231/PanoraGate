// SMRP stream replay / GFX parser migrated from smart-monitoring's smart_rdp_proxy_recording.hpp.
#pragma once
#include "smart_rdp_gfx.hpp"
#include <freerdp/codec/zgfx.h>
#include <cstdlib>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

class RdpReplayGraphics {
public:
    static constexpr size_t MaxPayload = 128U * 1024U * 1024U;
    using Error = std::function<void(const std::string&)>;
    using ReplaySink = std::function<bool(const std::vector<uint8_t>&, uint32_t, bool, uint64_t)>;
    RdpReplayGraphics(uint32_t width, uint32_t height, Error error, ReplaySink sink)
        : error_(std::move(error)), bridge_([this, sink = std::move(sink)](const std::vector<uint8_t>& bytes,
                                              uint32_t frame, bool end) {
              return sink(bytes, frame, end, replayTimeMicros_);
          }, [this](const std::string& message) { fail(message); }) {
        if (!zgfx_ || !bridge_.attach(&graphics_)) throw std::runtime_error("Cannot initialize RDP replay graphics");
        bridge_.desktop(width, height);
    }
    bool hadFrames() const { return bridge_.hadFrames(); }
    bool resetReplayGraphics() {
        if (!healthy_) return false;
        zgfx_context_reset(zgfx_.get(), TRUE);
        capsConfirmed_ = false;
        return true;
    }
    bool replayServerGraphics(const std::vector<uint8_t>& message, uint64_t timestampMicros) {
        if (!healthy_ || message.empty()) return false;
        replayTimeMicros_ = timestampMicros;
        return parseTarget(message);
    }
private:
    bool fail(const std::string& message) {
        healthy_ = false;
        error_(message);
        return false;
    }
    class Reader {
    public:
        Reader(const BYTE* bytes, size_t size) : data_(bytes), size_(size) {}
        size_t remaining() const { return size_ - position_; }
        uint8_t u8() { require(1); return data_[position_++]; }
        uint16_t u16() { const BYTE* p = take(2); return uint16_t(p[0]) | (uint16_t(p[1]) << 8); }
        uint32_t u32() {
            const BYTE* p = take(4);
            return uint32_t(p[0]) | (uint32_t(p[1]) << 8) | (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
        }
        uint64_t u64() { const uint64_t low = u32(); return low | (uint64_t(u32()) << 32); }
        uint32_t variable(uint8_t encoding) {
            if (encoding == 0) return u8();
            if (encoding == 1) return u16();
            if (encoding == 2) return u32();
            throw std::runtime_error("Invalid DVC integer width");
        }
        const BYTE* take(size_t count) { require(count); const BYTE* p = data_ + position_; position_ += count; return p; }
        RECTANGLE_16 rectangle() {
            RECTANGLE_16 r{};
            r.left = u16(); r.top = u16(); r.right = u16(); r.bottom = u16();
            if (r.left >= r.right || r.top >= r.bottom || r.right > 7680 || r.bottom > 4320)
                throw std::runtime_error("Invalid RDP graphics rectangle");
            return r;
        }
        void done() const { if (remaining()) throw std::runtime_error("Trailing RDP graphics PDU data"); }
    private:
        void require(size_t count) const {
            if (count > remaining()) throw std::runtime_error("Truncated RDP graphics PDU");
        }
        const BYTE* data_;
        size_t size_, position_ = 0;
    };

    bool parseTarget(const std::vector<uint8_t>& message) {
        // Check the advertised expansion size before the codec allocates it.
        Reader compressed(message.data(), message.size());
        const uint8_t descriptor = compressed.u8();
        if (descriptor == ZGFX_SEGMENTED_MULTIPART) {
            const uint16_t segments = compressed.u16();
            const uint32_t expanded = compressed.u32();
            if (!segments || !expanded || expanded > MaxPayload)
                return fail("RDP graphics decompression limit exceeded");
            for (uint16_t i = 0; i < segments; ++i) {
                const uint32_t length = compressed.u32();
                if (!length) return fail("Empty RDP graphics compression segment");
                compressed.take(length);
            }
            compressed.done();
        } else if (descriptor != ZGFX_SEGMENTED_SINGLE) {
            return fail("Invalid RDP graphics compression descriptor");
        }
        BYTE* expanded = nullptr;
        UINT32 size = 0;
        const int status = zgfx_decompress(zgfx_.get(), message.data(), static_cast<UINT32>(message.size()),
                                           &expanded, &size, 0);
        std::unique_ptr<BYTE, decltype(&std::free)> owned(expanded, &std::free);
        if (status < 0 || !expanded || !size || size > MaxPayload)
            return fail("Cannot decompress RDP graphics for recording");
        Reader stream(expanded, size);
        while (stream.remaining()) {
            const uint16_t command = stream.u16();
            const uint16_t flags = stream.u16();
            const uint32_t length = stream.u32();
            if (flags || length < 8 || length - 8 > stream.remaining())
                return fail("Invalid server RDP graphics PDU header");
            Reader p(stream.take(length - 8), length - 8);
            if (!parseGraphicsPdu(command, p)) return false;
            p.done();
        }
        return healthy_;
    }

    bool parseGraphicsPdu(uint16_t command, Reader& p) {
        if (command != RDPGFX_CMDID_CAPSCONFIRM && !capsConfirmed_)
            return fail("RDP graphics operation before capability confirmation");
        UINT result = ERROR_INVALID_DATA;
        switch (command) {
        case RDPGFX_CMDID_CAPSCONFIRM: {
            RDPGFX_CAPSET capability{};
            capability.version = p.u32(); capability.length = p.u32(); capability.flags = p.u32();
            if (capsConfirmed_ || capability.version != RDPGFX_CAPVERSION_81 || capability.length != 4)
                return fail("Target did not select auditable RDP graphics 8.1");
            RDPGFX_CAPS_CONFIRM_PDU value{&capability};
            result = graphics_.CapsConfirm(&graphics_, &value);
            capsConfirmed_ = result == CHANNEL_RC_OK;
            break;
        }
        case RDPGFX_CMDID_RESETGRAPHICS: {
            if (!capsConfirmed_) return fail("RDP desktop reset before capabilities");
            RDPGFX_RESET_GRAPHICS_PDU value{};
            value.width = p.u32(); value.height = p.u32(); value.monitorCount = p.u32();
            if (!value.monitorCount || value.monitorCount > 16 || p.remaining() != 320)
                return fail("Invalid RDP desktop reset PDU");
            p.take(p.remaining()); // MONITOR_DEF records and mandatory fixed-size padding.
            result = graphics_.ResetGraphics(&graphics_, &value);
            break;
        }
        case RDPGFX_CMDID_CREATESURFACE: {
            RDPGFX_CREATE_SURFACE_PDU value{};
            value.surfaceId = p.u16(); value.width = p.u16(); value.height = p.u16();
            value.pixelFormat = static_cast<RDPGFX_PIXELFORMAT>(p.u8());
            if (!pixelFormat(value.pixelFormat)) return fail("Unsupported RDP surface pixel format");
            result = graphics_.CreateSurface(&graphics_, &value);
            break;
        }
        case RDPGFX_CMDID_DELETESURFACE: {
            RDPGFX_DELETE_SURFACE_PDU value{}; value.surfaceId = p.u16();
            result = graphics_.DeleteSurface(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_STARTFRAME: {
            RDPGFX_START_FRAME_PDU value{}; value.timestamp = p.u32(); value.frameId = p.u32();
            result = graphics_.StartFrame(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_ENDFRAME: {
            RDPGFX_END_FRAME_PDU value{}; value.frameId = p.u32();
            result = graphics_.EndFrame(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_WIRETOSURFACE_1: {
            RDPGFX_SURFACE_COMMAND value{};
            value.surfaceId = p.u16(); value.codecId = p.u16(); value.format = pixelFormat(p.u8());
            const RECTANGLE_16 rect = p.rectangle();
            value.left = rect.left; value.top = rect.top; value.right = rect.right; value.bottom = rect.bottom;
            value.width = rect.right - rect.left; value.height = rect.bottom - rect.top;
            value.length = p.u32();
            if (!value.format || !value.length || value.length != p.remaining() ||
                (value.codecId == RDPGFX_CODECID_UNCOMPRESSED &&
                 uint64_t(value.width) * value.height * 4 != value.length))
                return fail("Invalid RDP graphics surface payload");
            value.data = const_cast<BYTE*>(p.take(value.length));
            result = graphics_.SurfaceCommand(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_DELETEENCODINGCONTEXT: {
            RDPGFX_DELETE_ENCODING_CONTEXT_PDU value{};
            value.surfaceId = p.u16(); value.codecContextId = p.u32();
            result = graphics_.DeleteEncodingContext(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_SOLIDFILL: {
            RDPGFX_SOLID_FILL_PDU value{};
            value.surfaceId = p.u16(); value.fillPixel.B = p.u8(); value.fillPixel.G = p.u8();
            value.fillPixel.R = p.u8(); value.fillPixel.XA = p.u8(); value.fillRectCount = p.u16();
            if (!value.fillRectCount || p.remaining() != size_t(value.fillRectCount) * 8)
                return fail("Invalid RDP solid fill rectangle count");
            std::vector<RECTANGLE_16> rectangles;
            rectangles.reserve(value.fillRectCount);
            for (uint16_t i = 0; i < value.fillRectCount; ++i) rectangles.push_back(p.rectangle());
            value.fillRects = rectangles.data();
            result = graphics_.SolidFill(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_SURFACETOSURFACE: {
            RDPGFX_SURFACE_TO_SURFACE_PDU value{};
            value.surfaceIdSrc = p.u16(); value.surfaceIdDest = p.u16(); value.rectSrc = p.rectangle();
            value.destPtsCount = p.u16();
            auto points = readPoints(p, value.destPtsCount); value.destPts = points.data();
            result = graphics_.SurfaceToSurface(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_SURFACETOCACHE: {
            RDPGFX_SURFACE_TO_CACHE_PDU value{};
            value.surfaceId = p.u16(); value.cacheKey = p.u64(); value.cacheSlot = p.u16(); value.rectSrc = p.rectangle();
            result = graphics_.SurfaceToCache(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_CACHETOSURFACE: {
            RDPGFX_CACHE_TO_SURFACE_PDU value{};
            value.cacheSlot = p.u16(); value.surfaceId = p.u16(); value.destPtsCount = p.u16();
            auto points = readPoints(p, value.destPtsCount); value.destPts = points.data();
            result = graphics_.CacheToSurface(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_EVICTCACHEENTRY: {
            RDPGFX_EVICT_CACHE_ENTRY_PDU value{}; value.cacheSlot = p.u16();
            result = graphics_.EvictCacheEntry(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_MAPSURFACETOOUTPUT: {
            RDPGFX_MAP_SURFACE_TO_OUTPUT_PDU value{};
            value.surfaceId = p.u16(); value.reserved = p.u16(); value.outputOriginX = p.u32(); value.outputOriginY = p.u32();
            if (value.reserved || value.outputOriginX > 7680 || value.outputOriginY > 4320)
                return fail("Invalid RDP surface output mapping");
            result = graphics_.MapSurfaceToOutput(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_MAPSURFACETOSCALEDOUTPUT: {
            RDPGFX_MAP_SURFACE_TO_SCALED_OUTPUT_PDU value{};
            value.surfaceId = p.u16(); value.reserved = p.u16(); value.outputOriginX = p.u32(); value.outputOriginY = p.u32();
            value.targetWidth = p.u32(); value.targetHeight = p.u32();
            if (value.reserved || value.outputOriginX > 7680 || value.outputOriginY > 4320 ||
                !value.targetWidth || value.targetWidth > 7680 || !value.targetHeight || value.targetHeight > 4320)
                return fail("Invalid RDP scaled surface output mapping");
            result = graphics_.MapSurfaceToScaledOutput(&graphics_, &value); break;
        }
        case RDPGFX_CMDID_CACHEIMPORTREPLY: {
            RDPGFX_CACHE_IMPORT_REPLY_PDU value{}; value.importedEntriesCount = p.u16();
            if (value.importedEntriesCount) return fail("Target imported persistent RDP graphics cache");
            result = graphics_.CacheImportReply(&graphics_, &value); break;
        }
        default:
            return fail("Unsupported target RDP graphics command: " + std::to_string(command));
        }
        if (result != CHANNEL_RC_OK) return fail("RDP graphics operation could not be recorded");
        return true;
    }

    static uint32_t pixelFormat(uint32_t format) {
        if (format == GFX_PIXEL_FORMAT_XRGB_8888) return PIXEL_FORMAT_BGRX32;
        if (format == GFX_PIXEL_FORMAT_ARGB_8888) return PIXEL_FORMAT_BGRA32;
        return 0;
    }
    static std::vector<RDPGFX_POINT16> readPoints(Reader& p, uint16_t count) {
        if (!count || p.remaining() != size_t(count) * 4)
            throw std::runtime_error("Invalid RDP graphics destination point count");
        std::vector<RDPGFX_POINT16> points(count);
        for (auto& point : points) {
            point.x = p.u16(); point.y = p.u16();
            if (point.x > 7680 || point.y > 4320)
                throw std::runtime_error("Invalid RDP graphics destination point");
        }
        return points;
    }


    Error error_;
    std::unique_ptr<ZGFX_CONTEXT, decltype(&zgfx_context_free)> zgfx_{zgfx_context_new(FALSE), zgfx_context_free};
    RdpgfxClientContext graphics_{};
    bool healthy_ = true, capsConfirmed_ = false;
    uint64_t replayTimeMicros_ = 0;
    SmartGraphicsBridge bridge_;
};
