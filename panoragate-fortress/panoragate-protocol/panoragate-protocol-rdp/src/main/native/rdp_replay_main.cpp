// Offline SMRP decoder migrated from smart-monitoring's smart_rdp_proxy_transcode.cpp.
#include "rdp_replay_graphics.hpp"
#include <freerdp/channels/channels.h>
#ifdef _WIN32
#include <fcntl.h>
#include <io.h>
#endif

#include <freerdp/channels/drdynvc.h>
#include <winpr/crypto.h>
#include <array>
#include <charconv>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <stdexcept>
#include <string_view>

namespace {
using Bytes = std::vector<uint8_t>;
constexpr uint32_t MaxRecord = 16U * 1024 * 1024;
constexpr uint32_t MaxGraphics = static_cast<uint32_t>(RdpReplayGraphics::MaxPayload);
constexpr uint32_t StaticCompressed = 0x00200000;
constexpr uint8_t Pdu = 1, Input = 2, Config = 3, End = 255;

uint16_t be16(const uint8_t* p) { return uint16_t((uint16_t(p[0]) << 8) | p[1]); }
uint32_t be32(const uint8_t* p) { return (uint32_t(be16(p)) << 16) | be16(p + 2); }
uint64_t be64(const uint8_t* p) { return (uint64_t(be32(p)) << 32) | be32(p + 4); }
uint32_t le32(const uint8_t* p) {
    return uint32_t(p[0]) | (uint32_t(p[1]) << 8) | (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
}
void write32(uint8_t* p, uint32_t n) {
    p[0] = uint8_t(n >> 24); p[1] = uint8_t(n >> 16); p[2] = uint8_t(n >> 8); p[3] = uint8_t(n);
}
void write64(uint8_t* p, uint64_t n) { write32(p, uint32_t(n >> 32)); write32(p + 4, uint32_t(n)); }

uint32_t crc32(const Bytes& data) {
    static const auto table = [] {
        std::array<uint32_t, 256> values{};
        for (uint32_t i = 0; i < values.size(); ++i) {
            uint32_t crc = i;
            for (unsigned bit = 0; bit < 8; ++bit) crc = (crc >> 1) ^ (0xEDB88320U & (0U - (crc & 1U)));
            values[i] = crc;
        }
        return values;
    }();
    uint32_t crc = 0xFFFFFFFFU;
    for (uint8_t byte : data) crc = (crc >> 8) ^ table[(crc ^ byte) & 0xFF];
    return crc ^ 0xFFFFFFFFU;
}

uint64_t number(std::string_view text, uint64_t min, uint64_t max) {
    uint64_t value = 0;
    const auto parsed = std::from_chars(text.data(), text.data() + text.size(), value);
    if (parsed.ec != std::errc{} || parsed.ptr != text.data() + text.size() || value < min || value > max)
        throw std::runtime_error("Invalid offline replay parameters");
    return value;
}
std::array<uint8_t, 32> digestBytes(std::string_view text) {
    if (text.size() != 64) throw std::runtime_error("Invalid offline digest length");
    std::array<uint8_t, 32> digest{};
    for (size_t i = 0; i < digest.size(); ++i) {
        unsigned value = 0;
        const auto* begin = text.data() + i * 2;
        const auto result = std::from_chars(begin, begin + 2, value, 16);
        if (result.ec != std::errc{} || result.ptr != begin + 2)
            throw std::runtime_error("Invalid offline digest");
        digest[i] = static_cast<uint8_t>(value);
    }
    return digest;
}

struct Record { uint64_t time = 0; uint32_t type = 0; Bytes payload; };

class SmrpReader {
public:
    SmrpReader(const std::filesystem::path& path, uint64_t retained, std::string_view digest, bool complete)
        : input_(path, std::ios::binary), remaining_(retained), digest_(digestBytes(digest)), complete_(complete),
          sha_(winpr_Digest_New(), winpr_Digest_Free) {
        if (!input_ || !sha_ || !winpr_Digest_Init(sha_.get(), WINPR_MD_SHA256))
            throw std::runtime_error("Cannot initialize SMRP replay reader");
        std::array<uint8_t, 8> magic{};
        read(magic.data(), magic.size());
        if (std::memcmp(magic.data(), "SMRP0001", magic.size()) != 0)
            throw std::runtime_error("Invalid SMRP magic");
    }

    bool next(Record& record) {
        if (!remaining_) {
            if (!pdus_ || ended_ != complete_ || (complete_ && input_.peek() != std::ifstream::traits_type::eof()))
                throw std::runtime_error("SMRP source no longer matches the verified boundary");
            std::array<uint8_t, 32> digest{};
            if (!winpr_Digest_Final(sha_.get(), digest.data(), digest.size()) || digest != digest_)
                throw std::runtime_error("SMRP source digest changed before replay");
            return false;
        }
        std::array<uint8_t, 32> header{};
        read(header.data(), header.size());
        record.time = be64(header.data());
        record.type = be32(header.data() + 16);
        const auto size = be32(header.data() + 20);
        if (be64(header.data() + 8) != records_ + 1 || record.time < lastTime_ || record.time > INT64_MAX ||
            be32(header.data() + 28) || !size || size > MaxRecord || size > remaining_)
            throw std::runtime_error("Invalid SMRP record header");
        lastTime_ = record.time;
        record.payload.resize(size);
        read(record.payload.data(), size);
        if (crc32(record.payload) != be32(header.data() + 24))
            throw std::runtime_error("SMRP record checksum mismatch");
        if (record.type == End) {
            if (!complete_ || remaining_ || size != 48 || be64(record.payload.data()) != records_ ||
                be64(record.payload.data() + 8) != pdus_ ||
                !std::equal(digest_.begin(), digest_.end(), record.payload.begin() + 16))
                throw std::runtime_error("Invalid SMRP footer");
            ended_ = true;
        } else {
            if (record.type != Pdu && record.type != Input && record.type != Config)
                throw std::runtime_error("Unknown SMRP record type");
            if (!winpr_Digest_Update(sha_.get(), header.data(), header.size()) ||
                !winpr_Digest_Update(sha_.get(), record.payload.data(), record.payload.size()))
                throw std::runtime_error("Cannot update SMRP digest");
            if (record.type == Pdu) pdus_ += size;
            ++records_;
        }
        return true;
    }

private:
    void read(uint8_t* target, size_t size) {
        if (size > remaining_ || !input_.read(reinterpret_cast<char*>(target), std::streamsize(size)))
            throw std::runtime_error("Truncated verified SMRP records");
        remaining_ -= size;
    }

    std::ifstream input_;
    uint64_t remaining_, records_ = 0, lastTime_ = 0, pdus_ = 0;
    const std::array<uint8_t, 32> digest_;
    const bool complete_;
    bool ended_ = false;
    std::unique_ptr<WINPR_DIGEST_CTX, decltype(&winpr_Digest_Free)> sha_;
};

// Internal pipe framing only: microsecond timestamp, type, payload length, payload.
// The final packet reports the end of the verified timeline and any uncommitted suffix.
void emit(uint64_t time, uint32_t type, const uint8_t* bytes, size_t size) {
    std::array<uint8_t, 16> header{};
    write64(header.data(), time);
    write32(header.data() + 8, type);
    write32(header.data() + 12, static_cast<uint32_t>(size));
    if (std::fwrite(header.data(), 1, header.size(), stdout) != header.size() ||
        (size && std::fwrite(bytes, 1, size, stdout) != size))
        throw std::runtime_error("Cannot write decoded graphics to encoder");
}

class GraphicsReplay {
public:
    GraphicsReplay(uint16_t staticId, uint32_t width, uint32_t height)
        : staticId_(staticId), decoder_(width, height, [this](const std::string& message) { error_ = message; },
              [this](const Bytes& data, uint32_t frame, bool end, uint64_t micros) {
                  return writeGraphics(data, frame, end, micros);
              }) {
        if (!error_.empty()) throw std::runtime_error(error_);
        if (!compression_) throw std::runtime_error("Cannot initialize RDP dynamic-channel compression");
    }

    void accept(const Bytes& packet, uint64_t micros) {
        if (packet.size() < 14 || packet[0] != 3 || packet[1] != 0 ||
            packet[4] != 2 || packet[5] != 0xF0 || packet[6] != 0x80 || (packet[7] >> 2) != 26 ||
            be16(packet.data() + 10) != staticId_) return; // Ignore non-graphics MCS channels and fast-path.
        if (be16(packet.data() + 2) != packet.size()) throw std::runtime_error("Invalid graphics TPKT length");
        // MCS uses a one- or two-byte PER length, not ASN.1 BER.
        size_t offset = 14;
        uint32_t length = packet[13];
        if (length & 0x80) {
            if (offset == packet.size()) throw std::runtime_error("Truncated graphics MCS length");
            length = ((length & 0x7F) << 8) | packet[offset++];
        }
        if (length != packet.size() - offset || length < 8)
            throw std::runtime_error("Invalid graphics MCS payload length");
        const auto* start = packet.data() + offset;
        const auto total = le32(start), flags = le32(start + 4);
        if (flags & StaticCompressed) throw std::runtime_error("Unsupported static-channel bulk compression");
        if (flags & CHANNEL_FLAG_FIRST) {
            if (staticSize_ || !total || total > MaxGraphics)
                throw std::runtime_error("Invalid RDP static-channel fragment start");
            staticSize_ = total;
        }
        if (!staticSize_ || total != staticSize_ || length - 8 > staticSize_ - staticData_.size())
            throw std::runtime_error("Invalid RDP static-channel fragment");
        staticData_.insert(staticData_.end(), start + 8, start + length);
        if (flags & CHANNEL_FLAG_LAST) {
            if (staticData_.size() != staticSize_) throw std::runtime_error("Incomplete RDP static message");
            dynamicPacket(staticData_, micros);
            staticData_.clear();
            staticSize_ = 0;
        }
    }

    bool hasFrames() const { return decoder_.hadFrames(); }
    bool hasTail() const { return staticSize_ || dynamicSize_ || frameOpen_; }

private:
    struct Command { Bytes payload; uint64_t time; };

    bool writeGraphics(const Bytes& bytes, uint32_t frame, bool end, uint64_t time) {
        if (end) {
            if (!frameOpen_ || frame != frameId_) throw std::runtime_error("Mismatched offline RDP frame");
            for (const auto& command : commands_) emit(command.time, 2, command.payload.data(), command.payload.size());
            std::array<uint8_t, 4> payload{};
            write32(payload.data(), frame);
            emit(time, 3, payload.data(), payload.size());
            commands_.clear();
            commandBytes_ = 0;
            frameOpen_ = false;
        } else {
            if (bytes.size() < 4) throw std::runtime_error("Invalid offline RDP graphics command");
            if (be32(bytes.data()) == 14) {
                if (frameOpen_ || bytes.size() != 12) throw std::runtime_error("Nested offline RDP frame");
                frameOpen_ = true;
                frameId_ = be32(bytes.data() + 4);
            }
            if (!frameOpen_) emit(time, 2, bytes.data(), bytes.size());
            else {
                // Do not send partial frame contents to the encoder, even after a normal disconnect.
                if (bytes.size() + sizeof(Command) > MaxGraphics - commandBytes_ || commands_.size() >= 65536)
                    throw std::runtime_error("Offline RDP graphics frame exceeds memory budget");
                commandBytes_ += bytes.size() + sizeof(Command);
                commands_.push_back({bytes, time});
            }
        }
        return true;
    }

    static uint32_t variable(const uint8_t*& p, const uint8_t* end, unsigned selector) {
        static constexpr unsigned sizes[] = {1, 2, 4, 4};
        const unsigned size = sizes[selector & 3];
        if (static_cast<size_t>(end - p) < size) throw std::runtime_error("Truncated RDP dynamic channel header");
        uint32_t result = 0;
        for (unsigned i = 0; i < size; ++i) result |= uint32_t(*p++) << (i * 8);
        return result;
    }

    void dynamicPacket(const Bytes& packet, uint64_t micros) {
        const auto header = packet.front();
        const auto command = header >> 4;
        if (command != CREATE_REQUEST_PDU && command != CLOSE_REQUEST_PDU && command != DATA_FIRST_PDU &&
            command != DATA_PDU && command != DATA_FIRST_COMPRESSED_PDU && command != DATA_COMPRESSED_PDU) return;
        const uint8_t* p = packet.data() + 1;
        const uint8_t* end = packet.data() + packet.size();
        const auto channel = variable(p, end, header & 3);
        if (command == CREATE_REQUEST_PDU) {
            const auto* nul = std::find(p, end, uint8_t(0));
            if (nul == end || std::string_view(reinterpret_cast<const char*>(p), size_t(nul - p)) !=
                    RDPGFX_DVC_CHANNEL_NAME) return;
            if (gfxOpen_ || dynamicSize_ || frameOpen_ || !decoder_.resetReplayGraphics())
                throw std::runtime_error("Overlapping RDP graphics channels");
            gfxChannel_ = channel;
            gfxOpen_ = true;
            zgfx_context_reset(compression_.get(), TRUE);
            return;
        }
        if (!gfxOpen_ || channel != gfxChannel_) return;
        if (command == CLOSE_REQUEST_PDU) {
            if (dynamicSize_) throw std::runtime_error("RDP graphics channel closed inside a message");
            gfxOpen_ = false;
            gfxChannel_ = 0;
            return;
        }
        const bool first = command == DATA_FIRST_PDU || command == DATA_FIRST_COMPRESSED_PDU;
        if (first) {
            if (dynamicSize_) throw std::runtime_error("Nested RDP graphics message");
            dynamicSize_ = variable(p, end, (header >> 2) & 3);
            if (!dynamicSize_ || dynamicSize_ > MaxGraphics) throw std::runtime_error("Invalid RDP graphics length");
        }
        std::unique_ptr<BYTE, decltype(&std::free)> expanded(nullptr, std::free);
        auto size = static_cast<uint32_t>(end - p);
        if (command == DATA_FIRST_COMPRESSED_PDU || command == DATA_COMPRESSED_PDU) {
            BYTE* plain = nullptr;
            uint32_t plainSize = 0;
            if (!compression_ || !size || (p[0] == ZGFX_SEGMENTED_MULTIPART &&
                    (size < 7 || le32(p + 3) > MaxGraphics)) ||
                zgfx_decompress(compression_.get(), p, size, &plain, &plainSize, 0) < 0)
                throw std::runtime_error("Cannot decompress RDP dynamic-channel fragment");
            expanded.reset(plain);
            p = plain;
            size = plainSize;
        }
        if (!p || !size || size > MaxGraphics) throw std::runtime_error("Invalid RDP graphics fragment");
        if (!dynamicSize_) {
            send(Bytes(p, p + size), micros); // DATA can carry the entire message; DATA_FIRST is not required.
            return;
        }
        if (size > dynamicSize_ - dynamicData_.size()) throw std::runtime_error("RDP graphics message overflow");
        dynamicData_.insert(dynamicData_.end(), p, p + size);
        if (dynamicData_.size() == dynamicSize_) {
            send(dynamicData_, micros);
            dynamicSize_ = 0;
            dynamicData_.clear();
        }
    }

    void send(const Bytes& data, uint64_t micros) {
        if (!decoder_.replayServerGraphics(data, micros))
            throw std::runtime_error(error_.empty() ? "Offline RDP graphics decoding failed" : error_);
    }

    const uint16_t staticId_;
    std::string error_;
    RdpReplayGraphics decoder_;
    std::unique_ptr<ZGFX_CONTEXT, decltype(&zgfx_context_free)> compression_{zgfx_context_new(FALSE), zgfx_context_free};
    Bytes staticData_, dynamicData_;
    uint32_t staticSize_ = 0, dynamicSize_ = 0, gfxChannel_ = 0;
    bool gfxOpen_ = false, frameOpen_ = false;
    uint32_t frameId_ = 0;
    size_t commandBytes_ = 0;
    std::vector<Command> commands_;
};
} // namespace

int main(int argc, char** argv) {
    if (argc == 2 && std::string_view(argv[1]) == "--features") {
        std::puts("SMRP_STREAM_REPLAY_V1");
        return 0;
    }
    if (argc != 8 || std::string_view(argv[1]) != "--transcode-smrp") return 2;
    try {
#ifdef _WIN32
        if (_setmode(_fileno(stdin), _O_BINARY) < 0 || _setmode(_fileno(stdout), _O_BINARY) < 0)
            throw std::runtime_error("Cannot open binary graphics pipe");
#endif
        std::array<uint8_t, 4> pathHeader{};
        if (std::fread(pathHeader.data(), 1, pathHeader.size(), stdin) != pathHeader.size())
            throw std::runtime_error("Missing SMRP source path");
        const auto length = be32(pathHeader.data());
        if (!length || length > 128 * 1024) throw std::runtime_error("Invalid SMRP source path length");
        std::string source(length, '\0');
        if (std::fread(source.data(), 1, length, stdin) != length || source.find('\0') != std::string::npos)
            throw std::runtime_error("Invalid SMRP source path");
        const auto retained = number(argv[2], 8, INT64_MAX);
        const std::string_view complete(argv[4]);
        if (complete != "0" && complete != "1") throw std::runtime_error("Invalid SMRP boundary mode");
        SmrpReader reader(std::filesystem::u8path(source), retained, argv[3], complete == "1");
        const auto channel = number(argv[5], 1, UINT16_MAX - 1);
        const auto width = number(argv[6], 1, 7680), height = number(argv[7], 1, 4320);
        GraphicsReplay graphics(static_cast<uint16_t>(channel), uint32_t(width), uint32_t(height));
        Record record;
        uint64_t end = 0;
        while (reader.next(record)) {
            end = record.time / 1000;
            if (record.type == Pdu) graphics.accept(record.payload, end);
        }
        if (!graphics.hasFrames()) throw std::runtime_error("SMRP source contains no complete RDPGFX frames");
        const uint8_t tail = graphics.hasTail() ? 1 : 0;
        emit(end, End, &tail, 1);
        return std::fflush(stdout) == 0 ? 0 : 1;
    } catch (const std::exception& error) {
        std::fprintf(stderr, "SMRP replay failed: %s\n", error.what());
        return 1;
    } catch (...) {
        std::fprintf(stderr, "SMRP replay failed\n");
        return 1;
    }
}
