#include <Arduino.h>
#include <cstdio>
#include "Feedback.h"
SerialStub Serial; int gpioLevel[64];
static int failures = 0;
#define CHECK(name, cond) do { bool ok_ = (cond); printf("  [%s] %s\n", ok_ ? "PASS" : "FAIL", name); if (!ok_) ++failures; } while (0)
int main() {
    Feedback f; f.begin();
    int rises = 0, prev = 0; uint32_t t = 0;
    for (; t < 3000; t += 10) { f.update(false, t); }
    CHECK("silent while posture is fine", gpioLevel[5] == 0);
    for (; t < 6000; t += 10) { f.update(true, t); if (gpioLevel[5] && !prev) ++rises; prev = gpioLevel[5]; }
    CHECK("exactly 3 pulses in the first burst", rises == 3);
    CHECK("output off after burst (still tilted)", gpioLevel[5] == 0);
    rises = 0; prev = 0;
    for (; t < 3000 + 3000 + 20000 + 1800; t += 10) { f.update(true, t); if (gpioLevel[5] && !prev) ++rises; prev = gpioLevel[5]; }
    CHECK("one reminder burst after the 20 s cooldown", rises == 3);
    f.update(false, t); t += 10; rises = 0; prev = 0;
    for (uint32_t end = t + 1000; t < end; t += 10) { f.update(true, t); if (gpioLevel[5] && !prev) ++rises; prev = gpioLevel[5]; }
    CHECK("returning to neutral re-arms: next slouch pulses immediately", rises >= 1);
    printf("%d failed\n", failures); return failures ? 1 : 0;
}
