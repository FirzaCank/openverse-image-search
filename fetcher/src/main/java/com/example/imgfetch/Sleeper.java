package com.example.imgfetch;

import java.time.Duration;

// Lets tests replace real waiting with a recorder.
public interface Sleeper {

    void sleep(Duration duration);
}
