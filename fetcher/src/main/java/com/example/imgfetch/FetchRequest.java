package com.example.imgfetch;

import java.util.List;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record FetchRequest(List<@NotBlank String> classes, @Min(1) @Max(100) Integer perClass) {
}
