#include <cassert>
#include <cstdio>
#include "Expansion.h"
SimImu simImu[2][2];
TwoWire Wire(0);
int main() {
    Expansion adc;
    adc.begin(Wire);
    adc.tick(0);
    assert(!adc.ready() && adc.frame().bytes[14] == 255);
    simAdc.present = true;
    simAdc.counts[0] = 8000;
    simAdc.counts[3] = 15200;
    for (uint32_t now = 2500; now < 5000; now += 20) adc.tick(now);
    const auto reading = adc.frame();
    assert(adc.ready() && reading.bytes[3] == 7);
    assert(pw::u16(reading.bytes + 4) == 1000 && pw::u16(reading.bytes + 12) == 3800);
    assert(reading.bytes[14] == 55 && !reading.bytes[15]);
    simAdc.present = false;
    for (uint32_t now = 5000; now < 5300; now += 20) adc.tick(now);
    assert(!adc.ready() && adc.frame().bytes[3] == 0 && adc.frame().bytes[14] == 255);
    puts("optional ADC detection, reads, battery scale and disconnect passed");
}
