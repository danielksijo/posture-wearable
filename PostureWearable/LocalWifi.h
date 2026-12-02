#pragma once
#include "Protocol.h"

namespace localWifi {
void toggle();
void tick(const pw::Frame& caps, const pw::Frame (&tilt)[4], const pw::Frame& system);
}
