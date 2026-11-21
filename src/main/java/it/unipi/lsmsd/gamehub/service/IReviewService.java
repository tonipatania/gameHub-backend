package it.unipi.lsmsd.gamehub.service;

import it.unipi.lsmsd.gamehub.DTO.ReviewDTO;
import it.unipi.lsmsd.gamehub.model.Review;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;

public interface IReviewService {
    public List<Review> retrieveByTitleOrderByLikeCountDesc(ReviewDTO reviewDTO, int limit);

    public Page<Review> getGameReviews(String title, int page, int size);

    public Review createReview(ReviewDTO review);

    public Optional<Review> getReview(String id);

    public ResponseEntity<String> deleteReview(String id);
}
