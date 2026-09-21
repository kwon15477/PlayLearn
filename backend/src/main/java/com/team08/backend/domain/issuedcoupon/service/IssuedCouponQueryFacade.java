package com.team08.backend.domain.issuedcoupon.service;

import com.team08.backend.domain.issuedcoupon.dto.CouponListResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class IssuedCouponQueryFacade {

    private final AllUsersCouponMaterializer allUsersCouponMaterializer;
    private final IssuedCouponService issuedCouponService;

    public List<CouponListResponse> getMyCoupons(Long userId) {
        try {
            allUsersCouponMaterializer.materializeForUser(userId);
        } catch (Exception e) {
            log.warn("[쿠폰 JIT 발급] materialize 실패, 조회는 계속 진행합니다. userId={}", userId, e);
        }
        return issuedCouponService.getMyCoupons(userId);
    }
}
