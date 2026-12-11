package com.example.imgfetch;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.CONFLICT)
public class JobAlreadyRunningException extends RuntimeException {

    public JobAlreadyRunningException() {
        super("A fetch job is already running");
    }
}
