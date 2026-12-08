#pragma once
#include <map>
#include <string>
#include <vector>
#include <cstring>
#include <cstdint>
class Preferences {
public:
    static std::map<std::string, std::vector<uint8_t>>& nv() { static std::map<std::string, std::vector<uint8_t>> m; return m; }
    static bool failWrites;
    bool begin(const char*, bool) { return true; }
    size_t getBytesLength(const char* k) { auto it = nv().find(k); return it == nv().end() ? 0 : it->second.size(); }
    size_t getBytes(const char* k, void* b, size_t n) { auto it = nv().find(k); if (it == nv().end()) return 0; memcpy(b, it->second.data(), n); return n; }
    size_t putBytes(const char* k, const void* b, size_t n) { if (failWrites) return 0; nv()[k].assign((const uint8_t*)b, (const uint8_t*)b + n); return n; }
    uint16_t getUShort(const char* k, uint16_t d) { auto it = nv().find(k); if (it == nv().end()) return d; uint16_t v; memcpy(&v, it->second.data(), 2); return v; }
    size_t putUShort(const char* k, uint16_t v) { if (failWrites) return 0; nv()[k].assign((uint8_t*)&v, (uint8_t*)&v + 2); return 2; }
};
