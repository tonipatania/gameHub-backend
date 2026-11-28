package it.unipi.lsmsd.gamehub.service.impl;

import it.unipi.lsmsd.gamehub.DTO.ReplyRequestDTO;
import it.unipi.lsmsd.gamehub.model.Review;
import it.unipi.lsmsd.gamehub.model.ReviewReply;
import it.unipi.lsmsd.gamehub.repository.ReviewReplyRepository;
import it.unipi.lsmsd.gamehub.repository.ReviewRepository;
import it.unipi.lsmsd.gamehub.repository.UserNeo4jRepository;
import it.unipi.lsmsd.gamehub.service.INotificationService;
import it.unipi.lsmsd.gamehub.service.IReviewReplyService;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class ReviewReplyService implements IReviewReplyService {
    static final int MAX_REPLY_LENGTH = 500;
    // tetto di sicurezza: una recensione con migliaia di risposte non deve gonfiare il payload
    static final int MAX_REPLIES_PER_REVIEW = 100;
    static final int MAX_COUNT_IDS = 100;
    // dopo questo tempo il testo non si cambia piu': sotto potrebbero esserci gia' delle risposte
    static final Duration EDIT_WINDOW = Duration.ofMinutes(15);
    static final String DELETED_TEXT = "[deleted]";
    // al posto dello username di un account cancellato; la registrazione ammette solo
    // [A-Za-z0-9._-] (vedi RegistrationDTO), quindi nessun utente vero puo' chiamarsi cosi'
    static final String DELETED_USER = "[deleted]";

    @Autowired private ReviewReplyRepository replyRepository;
    @Autowired private ReviewRepository reviewRepository;
    @Autowired private MongoTemplate mongoTemplate;
    @Autowired private INotificationService notificationService;
    @Autowired private UserNeo4jRepository userNeo4jRepository;

    @Override
    public ResponseEntity<Object> createReply(String username, ReplyRequestDTO request) {
        try {
            if (request == null
                    || request.getReviewId() == null
                    || request.getReviewId().isBlank()
                    || request.getComment() == null
                    || request.getComment().isBlank()) {
                return new ResponseEntity<>(
                        "reviewId and comment are required", HttpStatus.BAD_REQUEST);
            }
            String comment = request.getComment().trim();
            if (comment.length() > MAX_REPLY_LENGTH) {
                return new ResponseEntity<>(
                        "reply too long, max " + MAX_REPLY_LENGTH + " characters",
                        HttpStatus.BAD_REQUEST);
            }

            Optional<Review> review = reviewRepository.findById(request.getReviewId());
            if (review.isEmpty()) {
                return new ResponseEntity<>("review not found", HttpStatus.NOT_FOUND);
            }
            String replyToId =
                    request.getReplyToId() == null || request.getReplyToId().isBlank()
                            ? null
                            : request.getReplyToId();
            String parentReplyId = null;
            String replyToUsername = null;
            if (replyToId == null) {
                // l'autore dice la sua nella recensione: le risposte dirette sono per gli altri
                if (username.equals(review.get().getUsername())) {
                    return new ResponseEntity<>(
                            "you cannot reply to your own review", HttpStatus.FORBIDDEN);
                }
            } else {
                // a una risposta si puo' rispondere anche se e' propria (si continua il proprio
                // thread): il divieto di sopra riguarda solo la recensione
                Optional<ReviewReply> target = replyRepository.findById(replyToId);
                if (target.isEmpty()) {
                    return new ResponseEntity<>("reply not found", HttpStatus.NOT_FOUND);
                }
                if (target.get().isDeleted()) {
                    return new ResponseEntity<>("reply was deleted", HttpStatus.CONFLICT);
                }
                if (!request.getReviewId().equals(target.get().getReviewId())) {
                    return new ResponseEntity<>(
                            "reply does not belong to this review", HttpStatus.BAD_REQUEST);
                }
                // massimo due livelli: rispondere a una risposta di secondo livello finisce sotto
                // lo stesso genitore
                parentReplyId =
                        target.get().getParentReplyId() != null
                                ? target.get().getParentReplyId()
                                : target.get().getId();
                replyToUsername = target.get().getUsername();
            }

            ReviewReply saved =
                    replyRepository.save(
                            new ReviewReply(
                                    null,
                                    request.getReviewId(),
                                    username,
                                    comment,
                                    Instant.now(),
                                    parentReplyId,
                                    replyToUsername));
            // chi ha ricevuto la risposta viene avvisato (best effort: non fa fallire la risposta)
            notificationService.notifyReply(username, review.get(), saved);
            return new ResponseEntity<>(saved, HttpStatus.CREATED);
        } catch (Exception e) {
            log.error("Errore in createReply", e);
            return new ResponseEntity<>(
                    "error creating the reply: " + e.getMessage(),
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @Override
    public List<ReviewReply> getReplies(String reviewId) {
        try {
            return replyRepository.findByReviewIdAndParentReplyIdIsNullOrderByCreatedAtAsc(
                    reviewId, PageRequest.of(0, MAX_REPLIES_PER_REVIEW));
        } catch (Exception e) {
            log.error("Errore in getReplies", e);
            return Collections.emptyList();
        }
    }

    @Override
    public List<ReviewReply> getChildReplies(String parentReplyId) {
        try {
            return replyRepository.findByParentReplyIdOrderByCreatedAtAsc(
                    parentReplyId, PageRequest.of(0, MAX_REPLIES_PER_REVIEW));
        } catch (Exception e) {
            log.error("Errore in getChildReplies", e);
            return Collections.emptyList();
        }
    }

    @Override
    public Map<String, Long> countReplies(List<String> reviewIds) {
        return countBy("reviewId", reviewIds, "countReplies");
    }

    @Override
    public Map<String, Long> countChildReplies(List<String> parentReplyIds) {
        return countBy("parentReplyId", parentReplyIds, "countChildReplies");
    }

    // conta le risposte raggruppando per field (per reviewId si contano entrambi i livelli)
    private Map<String, Long> countBy(String field, List<String> ids, String operation) {
        try {
            if (ids == null || ids.isEmpty()) {
                return Collections.emptyMap();
            }
            List<String> distinct = ids.stream().distinct().limit(MAX_COUNT_IDS).toList();
            Aggregation aggregation =
                    Aggregation.newAggregation(
                            Aggregation.match(Criteria.where(field).in(distinct)),
                            Aggregation.group(field).count().as("count"));
            Map<String, Long> counts = new HashMap<>();
            for (Document row :
                    mongoTemplate
                            .aggregate(aggregation, "review_replies", Document.class)
                            .getMappedResults()) {
                counts.put(row.getString("_id"), ((Number) row.get("count")).longValue());
            }
            return counts;
        } catch (Exception e) {
            log.error("Errore in {}", operation, e);
            return Collections.emptyMap();
        }
    }

    @Override
    public ResponseEntity<String> deleteReply(String replyId, String username) {
        try {
            Optional<ReviewReply> reply = replyRepository.findById(replyId);
            if (reply.isEmpty()) {
                return new ResponseEntity<>("reply not found", HttpStatus.NOT_FOUND);
            }
            if (!username.equals(reply.get().getUsername())) {
                return new ResponseEntity<>(
                        "only the author can delete a reply", HttpStatus.FORBIDDEN);
            }
            if (reply.get().isDeleted()) {
                return new ResponseEntity<>("reply was already deleted", HttpStatus.CONFLICT);
            }
            // cancellazione logica: le risposte sotto restano leggibili nel loro contesto
            reply.get().setDeleted(true);
            reply.get().setComment(DELETED_TEXT);
            replyRepository.save(reply.get());
            notificationService.removeReply(replyId);
            return new ResponseEntity<>("reply deleted", HttpStatus.OK);
        } catch (Exception e) {
            log.error("Errore in deleteReply", e);
            return new ResponseEntity<>(
                    "error deleting the reply: " + e.getMessage(),
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @Override
    public ResponseEntity<Object> editReply(String replyId, String username, String comment) {
        try {
            if (comment == null || comment.isBlank()) {
                return new ResponseEntity<>("comment is required", HttpStatus.BAD_REQUEST);
            }
            String text = comment.trim();
            if (text.length() > MAX_REPLY_LENGTH) {
                return new ResponseEntity<>(
                        "reply too long, max " + MAX_REPLY_LENGTH + " characters",
                        HttpStatus.BAD_REQUEST);
            }
            Optional<ReviewReply> found = replyRepository.findById(replyId);
            if (found.isEmpty()) {
                return new ResponseEntity<>("reply not found", HttpStatus.NOT_FOUND);
            }
            ReviewReply reply = found.get();
            if (!username.equals(reply.getUsername())) {
                return new ResponseEntity<>(
                        "only the author can edit a reply", HttpStatus.FORBIDDEN);
            }
            if (reply.isDeleted()) {
                return new ResponseEntity<>("reply was deleted", HttpStatus.CONFLICT);
            }
            if (Instant.now().isAfter(reply.getCreatedAt().plus(EDIT_WINDOW))) {
                return new ResponseEntity<>(
                        "edit window expired, replies can be edited for "
                                + EDIT_WINDOW.toMinutes()
                                + " minutes",
                        HttpStatus.FORBIDDEN);
            }
            reply.setComment(text);
            reply.setEditedAt(Instant.now());
            ReviewReply saved = replyRepository.save(reply);
            notificationService.updateReplyExcerpt(replyId, text);
            return new ResponseEntity<>(saved, HttpStatus.OK);
        } catch (Exception e) {
            log.error("Errore in editReply", e);
            return new ResponseEntity<>(
                    "error editing the reply: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @Override
    public ResponseEntity<Object> likeReply(String replyId, String username) {
        try {
            Optional<ReviewReply> found = replyRepository.findById(replyId);
            if (found.isEmpty()) {
                return new ResponseEntity<>("reply not found", HttpStatus.NOT_FOUND);
            }
            ReviewReply reply = found.get();
            // non si mette like ai propri contenuti: va controllato prima di toccare il grafo
            if (username.equals(reply.getUsername())) {
                return new ResponseEntity<>("you cannot like your own reply", HttpStatus.FORBIDDEN);
            }
            if (reply.isDeleted()) {
                return new ResponseEntity<>("reply was deleted", HttpStatus.CONFLICT);
            }

            Boolean alreadyLiked = userNeo4jRepository.addLikeToReply(username, replyId);
            if (alreadyLiked == null) {
                // nessuna riga: l'utente non esiste nel grafo, quindi non e' stato scritto nulla
                return new ResponseEntity<>(
                        "user not found in the graph", HttpStatus.INTERNAL_SERVER_ERROR);
            }
            if (alreadyLiked) {
                return new ResponseEntity<>(reply, HttpStatus.OK);
            }

            ReviewReply updated;
            try {
                updated = changeLikeCount(Criteria.where("_id").is(replyId), 1);
            } catch (Exception e) {
                // write-then-rollback: senza il contatore su Mongo il like nel grafo non deve
                // restare
                rollbackLike(username, replyId, true);
                throw e;
            }
            if (updated == null) {
                rollbackLike(username, replyId, true);
                return new ResponseEntity<>("reply not found", HttpStatus.NOT_FOUND);
            }
            notifyLikeBestEffort(username, updated);
            return new ResponseEntity<>(updated, HttpStatus.OK);
        } catch (Exception e) {
            log.error("Errore in likeReply", e);
            return new ResponseEntity<>(
                    "error liking the reply: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @Override
    public ResponseEntity<Object> unlikeReply(String replyId, String username) {
        try {
            Optional<ReviewReply> found = replyRepository.findById(replyId);
            if (found.isEmpty()) {
                return new ResponseEntity<>("reply not found", HttpStatus.NOT_FOUND);
            }
            Long removed = userNeo4jRepository.removeLikeFromReply(username, replyId);
            if (removed == null || removed == 0) {
                // il like non c'era: il contatore non si tocca
                return new ResponseEntity<>(found.get(), HttpStatus.OK);
            }

            ReviewReply updated;
            try {
                // likeCount > 0: un contatore gia' a zero non scende sotto
                updated =
                        changeLikeCount(
                                Criteria.where("_id").is(replyId).and("likeCount").gt(0), -1);
            } catch (Exception e) {
                rollbackLike(username, replyId, false);
                throw e;
            }
            notificationService.removeReplyLike(username, replyId);
            return new ResponseEntity<>(
                    updated != null
                            ? updated
                            : replyRepository.findById(replyId).orElse(found.get()),
                    HttpStatus.OK);
        } catch (Exception e) {
            log.error("Errore in unlikeReply", e);
            return new ResponseEntity<>(
                    "error removing the like: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @Override
    public List<String> getLikedReplyIds(String username) {
        try {
            return userNeo4jRepository.findLikedReplyIds(username);
        } catch (Exception e) {
            log.error("Errore in getLikedReplyIds", e);
            return Collections.emptyList();
        }
    }

    // $inc atomico: due like quasi simultanei non si perdono con un read-modify-write
    private ReviewReply changeLikeCount(Criteria criteria, int delta) {
        return mongoTemplate.findAndModify(
                Query.query(criteria),
                new Update().inc("likeCount", delta),
                FindAndModifyOptions.options().returnNew(true),
                ReviewReply.class);
    }

    // annulla il passo sul grafo quando quello su Mongo e' fallito; non deve mascherare l'errore
    // originale. wasAdd: true = il like era stato aggiunto (lo tolgo), false = era stato tolto
    private void rollbackLike(String username, String replyId, boolean wasAdd) {
        try {
            if (wasAdd) {
                userNeo4jRepository.removeLikeFromReply(username, replyId);
            } else {
                userNeo4jRepository.addLikeToReply(username, replyId);
            }
        } catch (Exception e) {
            log.error("Rollback del like alla risposta {} fallito", replyId, e);
        }
    }

    private void notifyLikeBestEffort(String username, ReviewReply reply) {
        try {
            reviewRepository
                    .findById(reply.getReviewId())
                    .ifPresent(
                            review -> notificationService.notifyReplyLike(username, review, reply));
        } catch (Exception e) {
            log.error("Errore nella notifica del like alla risposta", e);
        }
    }

    @Override
    public void removeRepliesOfReviews(Collection<String> reviewIds) {
        if (reviewIds == null || reviewIds.isEmpty()) {
            return;
        }
        List<String> replyIds =
                replyRepository.findIdsByReviewIdIn(reviewIds).stream()
                        .map(ReviewReply::getId)
                        .toList();
        if (replyIds.isEmpty()) {
            return;
        }
        userNeo4jRepository.deleteReplyNodesByIdIn(replyIds);
        replyRepository.deleteByReviewIdIn(reviewIds);
    }

    @Override
    public void anonymizeUserReplies(String username) {
        mongoTemplate.updateMulti(
                Query.query(Criteria.where("username").is(username)),
                new Update()
                        .set("deleted", true)
                        .set("comment", DELETED_TEXT)
                        .set("username", DELETED_USER)
                        .unset("editedAt"),
                ReviewReply.class);
        mongoTemplate.updateMulti(
                Query.query(Criteria.where("replyToUsername").is(username)),
                new Update().set("replyToUsername", DELETED_USER),
                ReviewReply.class);
    }

    @Override
    public void removeGivenReplyLikes(String username) {
        List<String> likedIds = userNeo4jRepository.consumeAllLikedReplyIds(username);
        if (likedIds == null || likedIds.isEmpty()) {
            return;
        }
        // >0 come in unlikeReply: il contatore non scende mai sotto zero
        mongoTemplate.updateMulti(
                Query.query(Criteria.where("_id").in(likedIds).and("likeCount").gt(0)),
                new Update().inc("likeCount", -1),
                ReviewReply.class);
    }
}
