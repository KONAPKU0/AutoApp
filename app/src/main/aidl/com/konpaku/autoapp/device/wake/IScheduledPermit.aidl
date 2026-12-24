package com.konpaku.autoapp.device.wake;
interface IScheduledPermit {
    boolean active();
    char[] claim();
    boolean needsPin();
}
