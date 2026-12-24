package com.konpaku.autoapp.device.wake;
import com.konpaku.autoapp.device.wake.IScheduledPermit;

// Bound only for one locally scheduled alarm. No gesture, command or key API.
interface IScheduledWake {
    int wake(IScheduledPermit permit) = 1;
    void destroy() = 16777114;
}
