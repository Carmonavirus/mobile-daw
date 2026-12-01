// Denormal guard. When a filter's input stops, its state decays towards zero and eventually
// becomes "subnormal" (smaller than ~1e-38 for float). Many CPUs handle those numbers tens of
// times slower, so a silent track can suddenly cost more than a loud one. Android's ARM cores
// and WebAssembly don't flush them for us, so recursive state (filters, feedback, envelopes,
// smoothers) is snapped to zero once it is far below anything audible. Call once per block.
#pragma once

#include <cmath>

namespace daw::fx {

// -300 dB: far below the 24-bit noise floor (-144 dB), far above the subnormal range.
inline void flushDenormal(float& v) {
    if (std::fabs(v) < 1e-15f) v = 0.0f;
}
inline void flushDenormal(double& v) {
    if (std::fabs(v) < 1e-15) v = 0.0;
}

}  // namespace daw::fx
