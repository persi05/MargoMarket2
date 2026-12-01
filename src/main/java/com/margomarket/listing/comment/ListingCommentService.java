package com.margomarket.listing.comment;

import com.margomarket.listing.Listing;
import com.margomarket.listing.internal.ListingRepository;
import com.margomarket.moderation.ModerationScope;
import com.margomarket.moderation.UserModerationService;
import com.margomarket.shared.ForbiddenOperationException;
import com.margomarket.shared.NotFoundException;
import com.margomarket.textmoderation.TextModerationService;
import com.margomarket.user.PublicNames;
import com.margomarket.user.User;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ListingCommentService {

    private static final int PAGE_SIZE = 30;
    private static final int DELETE_WINDOW_MINUTES = 15;

    private final UserModerationService userModeration;
    private final ListingRepository listingRepository;
    private final ListingCommentRepository commentRepository;
    private final TextModerationService moderation;
    private final DiscussionCooldownService cooldown;

    public CommentPostingStatus postingStatus(Long listingId, User author) {
        getListing(listingId);
        return author.isAdmin() ? cooldown.unrestrictedStatus() : cooldown.status(listingId, author.getId());
    }

    public Page<ListingCommentResponse> getComments(Long listingId, int page, User viewer) {
        Listing listing = getListing(listingId);
        var masker = moderation.masker();
        return commentRepository.findByListingIdOrderByIdDesc(
                listingId, PageRequest.of(Math.max(0, page - 1), PAGE_SIZE)
        ).map(comment -> toResponse(comment, listing.getUser().getId(), viewer, masker));
    }

    @Transactional
    public ListingCommentResponse addComment(Long listingId, String body, User author) {
        userModeration.requireAllowed(author, ModerationScope.COMMENTS);
        Listing listing = getListing(listingId);
        if (!listing.isActive()) {
            throw new IllegalArgumentException("Dyskusja przy tym ogłoszeniu jest zamknięta.");
        }

        String trimmedBody = body.trim();
        var masker = moderation.masker();
        String maskedBody = masker.apply(trimmedBody);
        if (!author.isAdmin()) {
            cooldown.claim(listingId, author.getId(), !maskedBody.equals(trimmedBody));
        }
        ListingComment comment = new ListingComment();
        comment.setListing(listing);
        comment.setAuthor(author);
        comment.setBody(maskedBody);
        return toResponse(commentRepository.save(comment), listing.getUser().getId(), author, masker);
    }

    @Transactional
    public void deleteComment(Long listingId, Long commentId, User user) {
        ListingComment comment = commentRepository.findById(commentId)
                .orElseThrow(() -> new NotFoundException("Komentarz nie istnieje"));
        if (!comment.getListing().getId().equals(listingId)) {
            throw new NotFoundException("Komentarz nie istnieje w tym ogłoszeniu");
        }
        if (!canDelete(comment, user)) {
            throw new ForbiddenOperationException("Możesz usunąć swój komentarz przez 15 minut od wysłania.");
        }
        commentRepository.delete(comment);
    }

    private Listing getListing(Long listingId) {
        return listingRepository.findByIdWithDetails(listingId)
                .orElseThrow(() -> new NotFoundException("Ogłoszenie nie istnieje"));
    }

    private ListingCommentResponse toResponse(ListingComment comment, Long sellerId, User viewer,
                                             java.util.function.UnaryOperator<String> masker) {
        return new ListingCommentResponse(
                comment.getId(),
                comment.getAuthor().getId(),
                PublicNames.name(comment.getAuthor()),
                sellerId.equals(comment.getAuthor().getId()),
                masker.apply(comment.getBody()),
                comment.getCreatedAt(),
                canDelete(comment, viewer)
        );
    }

    private boolean canDelete(ListingComment comment, User viewer) {
        if (viewer == null) {
            return false;
        }
        if (viewer.isAdmin()) {
            return true;
        }
        return viewer.getId().equals(comment.getAuthor().getId())
                && comment.getCreatedAt() != null
                && !comment.getCreatedAt().isBefore(LocalDateTime.now().minusMinutes(DELETE_WINDOW_MINUTES));
    }
}
