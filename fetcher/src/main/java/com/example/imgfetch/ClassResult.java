package com.example.imgfetch;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ClassResult(int saved, int existing, int failed, String error) {
}
