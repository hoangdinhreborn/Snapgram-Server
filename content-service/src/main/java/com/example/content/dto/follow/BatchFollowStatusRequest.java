package com.example.content.dto.follow;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class BatchFollowStatusRequest {
    @NotNull
    @Size(max = 50)
    private List<@NotNull UUID> targetUserIds;
}
