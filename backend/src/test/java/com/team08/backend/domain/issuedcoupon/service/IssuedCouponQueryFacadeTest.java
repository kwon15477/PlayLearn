package com.team08.backend.domain.issuedcoupon.service;

import com.team08.backend.domain.issuedcoupon.dto.CouponListResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IssuedCouponQueryFacadeTest {

    @Mock
    private AllUsersCouponMaterializer allUsersCouponMaterializer;

    @Mock
    private IssuedCouponService issuedCouponService;

    private IssuedCouponQueryFacade issuedCouponQueryFacade;

    private final Long userId = 1L;

    @BeforeEach
    void setUp() {
        issuedCouponQueryFacade = new IssuedCouponQueryFacade(allUsersCouponMaterializer, issuedCouponService);
    }

    @Test
    @DisplayName("성공: materialize가 정상 동작하면 조회 결과를 그대로 반환한다")
    void getMyCoupons_success() {
        List<CouponListResponse> expected = List.of();
        when(issuedCouponService.getMyCoupons(userId)).thenReturn(expected);

        List<CouponListResponse> result = issuedCouponQueryFacade.getMyCoupons(userId);

        assertThat(result).isSameAs(expected);
        verify(allUsersCouponMaterializer, times(1)).materializeForUser(userId);
        verify(issuedCouponService, times(1)).getMyCoupons(userId);
    }

    @Test
    @DisplayName("성공: materialize가 예외를 던져도 예외를 전파하지 않고 조회는 항상 성공한다")
    void getMyCoupons_materializeFails_stillReturnsCoupons() {
        List<CouponListResponse> expected = List.of();
        doThrow(new RuntimeException("materialize 실패")).when(allUsersCouponMaterializer).materializeForUser(userId);
        when(issuedCouponService.getMyCoupons(userId)).thenReturn(expected);

        List<CouponListResponse> result = issuedCouponQueryFacade.getMyCoupons(userId);

        assertThat(result).isSameAs(expected);
        verify(allUsersCouponMaterializer, times(1)).materializeForUser(userId);
        verify(issuedCouponService, times(1)).getMyCoupons(userId);
    }
}
