package com.margomarket.listing.auction;

import com.margomarket.shared.PageResponse;
import com.margomarket.user.User;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Tag(name = "Administracja: aukcje", description = "Unieważnianie ofert, zgłoszenia i ograniczenia aukcyjne")
@RestController
@RequestMapping("/api/admin/auctions")
@RequiredArgsConstructor
public class AdminAuctionController {

    private final AuctionModerationService moderation;

    public record Review(@NotBlank @Size(max = 1000) String reason, boolean invalidateBid) {}

    @PostMapping("/{id}/bids/{bidId}/invalidate")
    public void invalidate(
            @PathVariable long id,
            @PathVariable long bidId,
            @Valid @RequestBody AuctionController.Reason request,
            @AuthenticationPrincipal User user) {
        moderation.invalidate(id, bidId, user, request.reason());
    }

    @GetMapping("/register/{kind}")
    public PageResponse<Map<String, Object>> page(
            @PathVariable String kind,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "OPEN") String state,
            @AuthenticationPrincipal User user) {
        return moderation.page(kind, page, state, user);
    }

    @PostMapping("/restrictions/{id}/revoke")
    public void revoke(
            @PathVariable long id,
            @Valid @RequestBody AuctionController.Reason request,
            @AuthenticationPrincipal User user) {
        moderation.revoke(id, user, request.reason());
    }

    @PostMapping("/reports/{id}/review")
    public void review(
            @PathVariable long id,
            @Valid @RequestBody Review request,
            @AuthenticationPrincipal User user) {
        moderation.reviewReport(id, user, request.reason(), request.invalidateBid());
    }
}
