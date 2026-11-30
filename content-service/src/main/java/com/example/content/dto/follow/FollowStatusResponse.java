package com.example.content.dto.follow;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Trạng thái follow của người xem hiện tại với một user khác. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FollowStatusResponse {
    /** True chỉ khi đã được chấp nhận follow (ACCEPTED); false khi PENDING hoặc chưa follow. */
    private boolean following;
    /** ACCEPTED | PENDING | SELF | null khi chưa follow. */
    private String status;
}
