package com.wajeeh.swifttts;
class SwitcherService { long stopAt = Long.MAX_VALUE; boolean isStopRequested() { return System.currentTimeMillis() >= stopAt; } }
