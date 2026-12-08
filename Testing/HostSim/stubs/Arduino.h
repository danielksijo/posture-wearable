#pragma once
#include <cstdint>
#include <cstddef>
#include <cstdio>
#include <cstdarg>
#include <cmath>
static const uint8_t SDA = 21;
static const uint8_t SCL = 22;
struct SerialStub {
    bool quiet = true;
    void printf(const char* fmt, ...) {
        if (quiet) return;
        va_list a; va_start(a, fmt); vprintf(fmt, a); va_end(a);
    }
    void println(const char* s) { if (!quiet) puts(s); }
};
extern SerialStub Serial;
#define OUTPUT 1
#define HIGH 1
#define LOW 0
extern int gpioLevel[64];
inline void pinMode(int, int) {}
inline void digitalWrite(int pin, int v) { gpioLevel[pin] = v; }
