package it.unipi.lsmsd.gamehub.service.impl;

import it.unipi.lsmsd.gamehub.DTO.ReviewDTO;
import it.unipi.lsmsd.gamehub.model.Game;
import it.unipi.lsmsd.gamehub.model.Review;
import it.unipi.lsmsd.gamehub.repository.GameRepository;
import it.unipi.lsmsd.gamehub.repository.LoginRepository;
import it.unipi.lsmsd.gamehub.repository.ReviewRepository;
import it.unipi.lsmsd.gamehub.service.IGameService;
import it.unipi.lsmsd.gamehub.service.INotificationService;
import it.unipi.lsmsd.gamehub.service.IReviewReplyService;
import it.unipi.lsmsd.gamehub.service.IReviewService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.modelmapper.ModelMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class ReviewService implements IReviewService {

    @Autowired private ReviewRepository reviewRepository;

    @Autowired private IReviewReplyService replyService;

    @Autowired private GameRepository gameRepository;

    @Autowired private LoginRepository loginRepository;

    @Autowired private IGameService gameService;

    @Autowired private INotificationService notificationService;

    @Override
    public List<Review> retrieveByTitleOrderByLikeCountDesc(ReviewDTO reviewDTO, int limit) {
        Pageable pageable = PageRequest.of(0, limit);
        return reviewRepository.findByTitleOrderByLikeCountDesc(reviewDTO.getTitle(), pageable);
    }

    @Override
    public Page<Review> getGameReviews(String title, int page, int size) {
        // tetto alla dimensione pagina: e' un parametro del client
        Pageable pageable =
                PageRequest.of(
                        Math.max(page, 0),
                        Math.min(Math.max(size, 1), 50),
                        Sort.by(Sort.Direction.DESC, "likeCount"));
        return reviewRepository.findByTitleAndCommentNot(title, "", pageable);
    }

    // TENGO LOCALE
    @Override
    public Review createReview(ReviewDTO reviewDTO) {
        // converto il dto in model entity
        try {
            List<Game> game = gameRepository.findByName(reviewDTO.getTitle());
            // check both if the game is present in the db and if the user is present in the db
            if (game != null && loginRepository.findByUsername(reviewDTO.getUsername()) != null) {
                ModelMapper modelMapper = new ModelMapper();
                Review review = modelMapper.map(reviewDTO, Review.class);
                review.setCreatedAt(Instant.now());
                // inserisco il model nel db

                reviewRepository.save(review);

                // keep the embedded top-reviews list on the game document in sync
                gameService.updateGameReviewFromScratch(game.get(0), 20);

                return review;
            }
            return null;
        } catch (Exception e) {
            log.error("Errore nella creazione del gioco", e);
            return null;
        }
    }

    @Override
    public Optional<Review> getReview(String id) {
        return reviewRepository.findById(id);
    }

    @Override
    public ResponseEntity<String> deleteReview(String id) {
        try {
            Optional<Review> review = reviewRepository.findById(id);
            if (review.isEmpty()) {
                return new ResponseEntity<>("Review not found", HttpStatus.NOT_FOUND);
            }

            // le risposte non hanno senso senza la recensione a cui rispondono. Vanno prima di
            // lei: se la pulizia (anche del grafo) fallisce la recensione c'e' ancora e la
            // cancellazione si puo' ritentare, invece di lasciare risposte orfane per sempre
            replyService.removeRepliesOfReviews(List.of(id));
            reviewRepository.deleteById(id);
            notificationService.removeForReview(id);

            List<Game> game = gameRepository.findByName(review.get().getTitle());
            if (game != null && !game.isEmpty()) {
                gameService.updateGameReviewFromScratch(game.get(0), 20);
            }

            return new ResponseEntity<>("review deleted", HttpStatus.OK);
        } catch (Exception e) {
            log.error("Errore in deleteReview", e);
            return new ResponseEntity<>(
                    "Error in deleting the review: " + e.getMessage(),
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }
}
