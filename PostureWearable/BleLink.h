#pragma once
#include <Arduino.h>
#include "Protocol.h"

namespace bleLink {
void begin(const pw::Frame& manifest);
void publishManifest(const pw::Frame& frame);
void send(const pw::Frame& frame);
bool receive(pw::Command& command, uint32_t& session);
uint32_t session();
void tick();
void scheduleForget();
}

