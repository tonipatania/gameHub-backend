package it.unipi.lsmsd.gamehub.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import it.unipi.lsmsd.gamehub.DTO.ReplyRequestDTO;
import it.unipi.lsmsd.gamehub.model.Review;
import it.unipi.lsmsd.gamehub.model.ReviewReply;
import it.unipi.lsmsd.gamehub.repository.ReviewReplyRepository;
import it.unipi.lsmsd.gamehub.repository.ReviewRepository;
import it.unipi.lsmsd.gamehub.repository.UserNeo4jRepository;
import it.unipi.lsmsd.gamehub.service.INotificationService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.UpdateDefinition;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@ExtendWith(MockitoExtension.class)
class ReviewReplyServiceTest {

    @Mock private ReviewReplyRepository replyRepository;
    @Mock private ReviewRepository reviewRepository;
    @Mock private MongoTemplate mongoTemplate;
    @Mock private INotificationService notificationService;
    @Mock private UserNeo4jRepository userNeo4jRepository;

    @InjectMocks private ReviewReplyService replyService;

    private Review reviewBy(String username) {
        Review review = new Review();
        review.setId("r1");
        review.setUsername(username);
        return review;
    }

    @Test
    void createReply_validReplyToSomeoneElsesReview_savesItWithTheTokenUsername() {
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Kaistlin")));
        when(replyRepository.save(any(ReviewReply.class))).thenAnswer(i -> i.getArgument(0));

        ResponseEntity<Object> response =
                replyService.createReply("Lunark", new ReplyRequestDTO("r1", "  Concordo!  "));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ReviewReply saved = (ReviewReply) response.getBody();
        assertThat(saved.getUsername()).isEqualTo("Lunark");
        assertThat(saved.getReviewId()).isEqualTo("r1");
        // il testo viene ripulito dagli spazi
        assertThat(saved.getComment()).isEqualTo("Concordo!");
        assertThat(saved.getCreatedAt()).isNotNull();
        // l'autore della recensione viene avvisato della risposta
        verify(notificationService).notifyReply(eq("Lunark"), any(Review.class), eq(saved));
    }

    private ReviewReply levelOneReplyBy(String username) {
        return new ReviewReply("p1", "r1", username, "Primo livello", Instant.now());
    }

    private ReviewReply levelTwoReplyBy(String username, String parentId, String addressee) {
        ReviewReply reply = new ReviewReply("p2", "r1", username, "Secondo livello", Instant.now());
        reply.setParentReplyId(parentId);
        reply.setReplyToUsername(addressee);
        return reply;
    }

    private ReviewReply createReplyTo(String replyToId, String username) {
        ResponseEntity<Object> response =
                replyService.createReply(username, new ReplyRequestDTO("r1", "Ciao", replyToId));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return (ReviewReply) response.getBody();
    }

    @Test
    void createReply_directlyToTheReview_isLevelOneWithNoParentNorAddressee() {
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Kaistlin")));
        when(replyRepository.save(any(ReviewReply.class))).thenAnswer(i -> i.getArgument(0));

        ReviewReply saved = createReplyTo(null, "Lunark");

        assertThat(saved.getParentReplyId()).isNull();
        assertThat(saved.getReplyToUsername()).isNull();
    }

    @Test
    void createReply_toALevelOneReply_isNestedUnderItAndAddressesItsAuthor() {
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Kaistlin")));
        when(replyRepository.findById("p1")).thenReturn(Optional.of(levelOneReplyBy("Lunark")));
        when(replyRepository.save(any(ReviewReply.class))).thenAnswer(i -> i.getArgument(0));

        ReviewReply saved = createReplyTo("p1", "Mario");

        assertThat(saved.getParentReplyId()).isEqualTo("p1");
        assertThat(saved.getReplyToUsername()).isEqualTo("Lunark");
        assertThat(saved.getReviewId()).isEqualTo("r1");
        verify(notificationService).notifyReply(eq("Mario"), any(Review.class), eq(saved));
    }

    @Test
    void createReply_toALevelTwoReply_staysAtLevelTwoUnderTheSameParentWithAMention() {
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Kaistlin")));
        // p2 e' una risposta di secondo livello di Mario sotto p1: rispondergli non crea il terzo
        // livello, finisce sotto p1 e si rivolge a Mario
        when(replyRepository.findById("p2"))
                .thenReturn(Optional.of(levelTwoReplyBy("Mario", "p1", "Lunark")));
        when(replyRepository.save(any(ReviewReply.class))).thenAnswer(i -> i.getArgument(0));

        ReviewReply saved = createReplyTo("p2", "Luigi");

        assertThat(saved.getParentReplyId()).isEqualTo("p1");
        assertThat(saved.getReplyToUsername()).isEqualTo("Mario");
    }

    @Test
    void createReply_reviewAuthorAnswersAReplyInOwnThread_isAllowed() {
        // non si risponde alla propria recensione, ma si puo' rispondere a chi ti ha risposto
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Kaistlin")));
        when(replyRepository.findById("p1")).thenReturn(Optional.of(levelOneReplyBy("Lunark")));
        when(replyRepository.save(any(ReviewReply.class))).thenAnswer(i -> i.getArgument(0));

        ReviewReply saved = createReplyTo("p1", "Kaistlin");

        assertThat(saved.getUsername()).isEqualTo("Kaistlin");
        assertThat(saved.getReplyToUsername()).isEqualTo("Lunark");
    }

    @Test
    void createReply_toOwnReplyInOwnThread_isAllowed() {
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Kaistlin")));
        when(replyRepository.findById("p1")).thenReturn(Optional.of(levelOneReplyBy("Lunark")));
        when(replyRepository.save(any(ReviewReply.class))).thenAnswer(i -> i.getArgument(0));

        ReviewReply saved = createReplyTo("p1", "Lunark");

        assertThat(saved.getParentReplyId()).isEqualTo("p1");
        assertThat(saved.getReplyToUsername()).isEqualTo("Lunark");
    }

    @Test
    void createReply_toOwnReviewEvenWithABlankReplyToId_isStillForbidden() {
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Lunark")));

        ResponseEntity<Object> response =
                replyService.createReply("Lunark", new ReplyRequestDTO("r1", "Ciao", "  "));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(replyRepository, never()).save(any(ReviewReply.class));
    }

    @Test
    void createReply_toUnknownReply_returnsNotFoundAndNothingIsSaved() {
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Kaistlin")));
        when(replyRepository.findById("missing")).thenReturn(Optional.empty());

        ResponseEntity<Object> response =
                replyService.createReply("Lunark", new ReplyRequestDTO("r1", "Ciao", "missing"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(replyRepository, never()).save(any(ReviewReply.class));
        verify(notificationService, never()).notifyReply(any(), any(), any());
    }

    @Test
    void createReply_toAReplyOfAnotherReview_returnsBadRequest() {
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Kaistlin")));
        ReviewReply foreign = new ReviewReply("p9", "r2", "Mario", "Altro thread", Instant.now());
        when(replyRepository.findById("p9")).thenReturn(Optional.of(foreign));

        ResponseEntity<Object> response =
                replyService.createReply("Lunark", new ReplyRequestDTO("r1", "Ciao", "p9"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(replyRepository, never()).save(any(ReviewReply.class));
    }

    @Test
    void getChildReplies_returnsTheRepliesUnderAParentFromTheRepository() {
        ReviewReply child = levelTwoReplyBy("Mario", "p1", "Lunark");
        when(replyRepository.findByParentReplyIdOrderByCreatedAtAsc(eq("p1"), any()))
                .thenReturn(List.of(child));

        assertThat(replyService.getChildReplies("p1")).containsExactly(child);
    }

    @Test
    void getChildReplies_repositoryThrows_returnsEmptyList() {
        when(replyRepository.findByParentReplyIdOrderByCreatedAtAsc(anyString(), any()))
                .thenThrow(new RuntimeException("boom"));

        assertThat(replyService.getChildReplies("p1")).isEmpty();
    }

    @Test
    void countChildReplies_noIds_returnsEmptyWithoutQuerying() {
        assertThat(replyService.countChildReplies(List.of())).isEmpty();
        assertThat(replyService.countChildReplies(null)).isEmpty();
        verify(mongoTemplate, never())
                .aggregate(
                        any(org.springframework.data.mongodb.core.aggregation.Aggregation.class),
                        anyString(),
                        any(Class.class));
    }

    @Test
    void createReply_toOwnReview_isForbiddenAndNothingIsSaved() {
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Lunark")));

        ResponseEntity<Object> response =
                replyService.createReply("Lunark", new ReplyRequestDTO("r1", "Grazie a me"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(replyRepository, never()).save(any(ReviewReply.class));
        verify(notificationService, never()).notifyReply(any(), any(), any());
    }

    @Test
    void createReply_reviewDoesNotExist_returnsNotFound() {
        when(reviewRepository.findById("missing")).thenReturn(Optional.empty());

        ResponseEntity<Object> response =
                replyService.createReply("Lunark", new ReplyRequestDTO("missing", "Ciao"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(replyRepository, never()).save(any(ReviewReply.class));
    }

    @Test
    void createReply_blankOrMissingFields_returnsBadRequest() {
        assertThat(
                        replyService
                                .createReply("Lunark", new ReplyRequestDTO("r1", "   "))
                                .getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(
                        replyService
                                .createReply("Lunark", new ReplyRequestDTO(null, "Ciao"))
                                .getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(replyService.createReply("Lunark", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        verify(reviewRepository, never()).findById(anyString());
    }

    @Test
    void createReply_textTooLong_returnsBadRequest() {
        String tooLong = "x".repeat(ReviewReplyService.MAX_REPLY_LENGTH + 1);

        ResponseEntity<Object> response =
                replyService.createReply("Lunark", new ReplyRequestDTO("r1", tooLong));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(replyRepository, never()).save(any(ReviewReply.class));
    }

    @Test
    void createReply_repositoryThrows_returnsInternalServerError() {
        when(reviewRepository.findById("r1")).thenThrow(new RuntimeException("boom"));

        ResponseEntity<Object> response =
                replyService.createReply("Lunark", new ReplyRequestDTO("r1", "Ciao"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    @Test
    void deleteReply_byItsAuthor_softDeletesItAndKeepsTheRow() {
        ReviewReply reply = new ReviewReply("p1", "r1", "Lunark", "Ciao", Instant.now());
        when(replyRepository.findById("p1")).thenReturn(Optional.of(reply));

        ResponseEntity<String> response = replyService.deleteReply("p1", "Lunark");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        ArgumentCaptor<ReviewReply> saved = ArgumentCaptor.forClass(ReviewReply.class);
        verify(replyRepository).save(saved.capture());
        assertThat(saved.getValue().getId()).isEqualTo("p1");
        assertThat(saved.getValue().isDeleted()).isTrue();
        // il testo originale non resta nel documento
        assertThat(saved.getValue().getComment()).isEqualTo(ReviewReplyService.DELETED_TEXT);
        // le risposte sotto di lei restano: la riga non si cancella mai
        verify(replyRepository, never()).deleteById(anyString());
        // senza la risposta non c'e' piu' nulla di cui avvisare
        verify(notificationService).removeReply("p1");
    }

    @Test
    void deleteReply_alreadyDeleted_returnsConflictAndChangesNothing() {
        ReviewReply reply = new ReviewReply("p1", "r1", "Lunark", "[deleted]", Instant.now());
        reply.setDeleted(true);
        when(replyRepository.findById("p1")).thenReturn(Optional.of(reply));

        ResponseEntity<String> response = replyService.deleteReply("p1", "Lunark");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(replyRepository, never()).save(any(ReviewReply.class));
    }

    @Test
    void deleteReply_bySomeoneElse_isForbidden() {
        when(replyRepository.findById("p1"))
                .thenReturn(
                        Optional.of(new ReviewReply("p1", "r1", "Lunark", "Ciao", Instant.now())));

        ResponseEntity<String> response = replyService.deleteReply("p1", "Kaistlin");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(replyRepository, never()).save(any(ReviewReply.class));
        verify(replyRepository, never()).deleteById(anyString());
    }

    @Test
    void createReply_toADeletedReply_returnsConflictAndNothingIsSaved() {
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(reviewBy("Kaistlin")));
        ReviewReply deleted = levelOneReplyBy("Lunark");
        deleted.setDeleted(true);
        when(replyRepository.findById("p1")).thenReturn(Optional.of(deleted));

        ResponseEntity<Object> response =
                replyService.createReply("Mario", new ReplyRequestDTO("r1", "Ciao", "p1"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(replyRepository, never()).save(any(ReviewReply.class));
        verify(notificationService, never()).notifyReply(any(), any(), any());
    }

    private ReviewReply replyCreatedMinutesAgo(long minutes) {
        return new ReviewReply(
                "p1", "r1", "Lunark", "Vecchio", Instant.now().minus(Duration.ofMinutes(minutes)));
    }

    @Test
    void editReply_byItsAuthorInsideTheWindow_updatesTextAndMarksItEdited() {
        when(replyRepository.findById("p1")).thenReturn(Optional.of(replyCreatedMinutesAgo(14)));
        when(replyRepository.save(any(ReviewReply.class))).thenAnswer(i -> i.getArgument(0));

        ResponseEntity<Object> response = replyService.editReply("p1", "Lunark", "  Nuovo  ");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        ReviewReply edited = (ReviewReply) response.getBody();
        assertThat(edited.getComment()).isEqualTo("Nuovo");
        assertThat(edited.getEditedAt()).isNotNull();
        // l'anteprima nella notifica gia' inviata non deve restare con il vecchio testo
        verify(notificationService).updateReplyExcerpt("p1", "Nuovo");
    }

    @Test
    void editReply_afterTheWindow_isForbiddenAndNothingChanges() {
        when(replyRepository.findById("p1")).thenReturn(Optional.of(replyCreatedMinutesAgo(16)));

        ResponseEntity<Object> response = replyService.editReply("p1", "Lunark", "Nuovo");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(replyRepository, never()).save(any(ReviewReply.class));
        verify(notificationService, never()).updateReplyExcerpt(anyString(), anyString());
    }

    @Test
    void editReply_bySomeoneElse_isForbidden() {
        when(replyRepository.findById("p1")).thenReturn(Optional.of(replyCreatedMinutesAgo(1)));

        ResponseEntity<Object> response = replyService.editReply("p1", "Kaistlin", "Nuovo");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(replyRepository, never()).save(any(ReviewReply.class));
    }

    @Test
    void editReply_deletedReply_returnsConflict() {
        ReviewReply deleted = replyCreatedMinutesAgo(1);
        deleted.setDeleted(true);
        when(replyRepository.findById("p1")).thenReturn(Optional.of(deleted));

        ResponseEntity<Object> response = replyService.editReply("p1", "Lunark", "Nuovo");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(replyRepository, never()).save(any(ReviewReply.class));
    }

    @Test
    void editReply_unknownReply_returnsNotFound() {
        when(replyRepository.findById("p1")).thenReturn(Optional.empty());

        assertThat(replyService.editReply("p1", "Lunark", "Nuovo").getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void editReply_invalidText_returnsBadRequestWithoutLoadingTheReply() {
        String tooLong = "x".repeat(ReviewReplyService.MAX_REPLY_LENGTH + 1);

        assertThat(replyService.editReply("p1", "Lunark", "   ").getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(replyService.editReply("p1", "Lunark", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(replyService.editReply("p1", "Lunark", tooLong).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        verify(replyRepository, never()).findById(anyString());
    }

    @Test
    void editReply_repositoryThrows_returnsInternalServerError() {
        when(replyRepository.findById("p1")).thenThrow(new RuntimeException("boom"));

        assertThat(replyService.editReply("p1", "Lunark", "Nuovo").getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    @Test
    void deleteReply_unknownReply_returnsNotFound() {
        when(replyRepository.findById("p1")).thenReturn(Optional.empty());

        assertThat(replyService.deleteReply("p1", "Lunark").getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void getReplies_repositoryThrows_returnsEmptyList() {
        when(replyRepository.findByReviewIdAndParentReplyIdIsNullOrderByCreatedAtAsc(
                        anyString(), any()))
                .thenThrow(new RuntimeException("boom"));

        assertThat(replyService.getReplies("r1")).isEmpty();
    }

    @Test
    void getReplies_returnsOnlyTheLevelOneRepliesOfTheReview() {
        ReviewReply top = levelOneReplyBy("Lunark");
        when(replyRepository.findByReviewIdAndParentReplyIdIsNullOrderByCreatedAtAsc(
                        eq("r1"), any()))
                .thenReturn(List.of(top));

        assertThat(replyService.getReplies("r1")).containsExactly(top);
    }

    @Test
    void countReplies_noIds_returnsEmptyWithoutQuerying() {
        assertThat(replyService.countReplies(List.of())).isEmpty();
        assertThat(replyService.countReplies(null)).isEmpty();
        verify(mongoTemplate, never())
                .aggregate(
                        any(org.springframework.data.mongodb.core.aggregation.Aggregation.class),
                        anyString(),
                        any(Class.class));
    }

    // --- like alle risposte ----------------------------------------------------------------

    private ReviewReply likedOnce(ReviewReply reply) {
        reply.setLikeCount(1);
        return reply;
    }

    private void incrementReturns(ReviewReply updated) {
        when(mongoTemplate.findAndModify(
                        any(Query.class),
                        any(UpdateDefinition.class),
                        any(FindAndModifyOptions.class),
                        eq(ReviewReply.class)))
                .thenReturn(updated);
    }

    @Test
    void likeReply_someoneElsesReply_addsTheEdgeBumpsTheCounterAndNotifiesTheAuthor() {
        ReviewReply reply = levelOneReplyBy("Lunark");
        when(replyRepository.findById("p1")).thenReturn(Optional.of(reply));
        when(userNeo4jRepository.addLikeToReply("Mario", "p1")).thenReturn(false);
        incrementReturns(likedOnce(reply));
        Review review = reviewBy("Kaistlin");
        when(reviewRepository.findById("r1")).thenReturn(Optional.of(review));

        ResponseEntity<Object> response = replyService.likeReply("p1", "Mario");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((ReviewReply) response.getBody()).getLikeCount()).isEqualTo(1);
        verify(notificationService).notifyReplyLike("Mario", review, reply);
    }

    @Test
    void likeReply_ownReply_isForbiddenAndNothingIsWritten() {
        when(replyRepository.findById("p1")).thenReturn(Optional.of(levelOneReplyBy("Lunark")));

        ResponseEntity<Object> response = replyService.likeReply("p1", "Lunark");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(userNeo4jRepository, never()).addLikeToReply(anyString(), anyString());
        verify(mongoTemplate, never())
                .findAndModify(any(), any(UpdateDefinition.class), any(), eq(ReviewReply.class));
        verify(notificationService, never()).notifyReplyLike(any(), any(), any());
    }

    @Test
    void likeReply_unknownReply_returnsNotFound() {
        when(replyRepository.findById("p1")).thenReturn(Optional.empty());

        assertThat(replyService.likeReply("p1", "Mario").getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        verify(userNeo4jRepository, never()).addLikeToReply(anyString(), anyString());
    }

    @Test
    void likeReply_deletedReply_returnsConflictAndNothingIsWritten() {
        ReviewReply deleted = levelOneReplyBy("Lunark");
        deleted.setDeleted(true);
        when(replyRepository.findById("p1")).thenReturn(Optional.of(deleted));

        assertThat(replyService.likeReply("p1", "Mario").getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        verify(userNeo4jRepository, never()).addLikeToReply(anyString(), anyString());
    }

    @Test
    void likeReply_alreadyLiked_isIdempotentAndDoesNotCountOrNotifyTwice() {
        ReviewReply reply = likedOnce(levelOneReplyBy("Lunark"));
        when(replyRepository.findById("p1")).thenReturn(Optional.of(reply));
        when(userNeo4jRepository.addLikeToReply("Mario", "p1")).thenReturn(true);

        ResponseEntity<Object> response = replyService.likeReply("p1", "Mario");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((ReviewReply) response.getBody()).getLikeCount()).isEqualTo(1);
        verify(mongoTemplate, never())
                .findAndModify(any(), any(UpdateDefinition.class), any(), eq(ReviewReply.class));
        verify(notificationService, never()).notifyReplyLike(any(), any(), any());
    }

    @Test
    void likeReply_likerMissingInTheGraph_returnsServerErrorAndMongoIsUntouched() {
        when(replyRepository.findById("p1")).thenReturn(Optional.of(levelOneReplyBy("Lunark")));
        when(userNeo4jRepository.addLikeToReply("Mario", "p1")).thenReturn(null);

        assertThat(replyService.likeReply("p1", "Mario").getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        verify(mongoTemplate, never())
                .findAndModify(any(), any(UpdateDefinition.class), any(), eq(ReviewReply.class));
    }

    @Test
    void likeReply_neo4jThrows_returnsServerErrorAndMongoIsUntouched() {
        when(replyRepository.findById("p1")).thenReturn(Optional.of(levelOneReplyBy("Lunark")));
        when(userNeo4jRepository.addLikeToReply("Mario", "p1"))
                .thenThrow(new RuntimeException("neo4j down"));

        assertThat(replyService.likeReply("p1", "Mario").getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        verify(mongoTemplate, never())
                .findAndModify(any(), any(UpdateDefinition.class), any(), eq(ReviewReply.class));
        verify(userNeo4jRepository, never()).removeLikeFromReply(anyString(), anyString());
    }

    @Test
    void likeReply_mongoFailsAfterTheEdge_removesTheEdgeAgain() {
        when(replyRepository.findById("p1")).thenReturn(Optional.of(levelOneReplyBy("Lunark")));
        when(userNeo4jRepository.addLikeToReply("Mario", "p1")).thenReturn(false);
        when(mongoTemplate.findAndModify(
                        any(Query.class),
                        any(UpdateDefinition.class),
                        any(FindAndModifyOptions.class),
                        eq(ReviewReply.class)))
                .thenThrow(new RuntimeException("mongo down"));

        ResponseEntity<Object> response = replyService.likeReply("p1", "Mario");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        // write-then-rollback: nessun like "fantasma" nel grafo senza il contatore su Mongo
        verify(userNeo4jRepository).removeLikeFromReply("Mario", "p1");
        verify(notificationService, never()).notifyReplyLike(any(), any(), any());
    }

    @Test
    void likeReply_replyVanishesBeforeTheCounterUpdate_removesTheEdgeAndReturnsNotFound() {
        when(replyRepository.findById("p1")).thenReturn(Optional.of(levelOneReplyBy("Lunark")));
        when(userNeo4jRepository.addLikeToReply("Mario", "p1")).thenReturn(false);
        incrementReturns(null);

        assertThat(replyService.likeReply("p1", "Mario").getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        verify(userNeo4jRepository).removeLikeFromReply("Mario", "p1");
    }

    @Test
    void unlikeReply_whenLiked_removesTheEdgeDecrementsAndDropsTheNotification() {
        ReviewReply reply = likedOnce(levelOneReplyBy("Lunark"));
        when(replyRepository.findById("p1")).thenReturn(Optional.of(reply));
        when(userNeo4jRepository.removeLikeFromReply("Mario", "p1")).thenReturn(1L);
        reply.setLikeCount(0);
        incrementReturns(reply);

        ResponseEntity<Object> response = replyService.unlikeReply("p1", "Mario");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((ReviewReply) response.getBody()).getLikeCount()).isZero();
        verify(notificationService).removeReplyLike("Mario", "p1");
    }

    @Test
    void unlikeReply_whenNotLiked_changesNothing() {
        when(replyRepository.findById("p1")).thenReturn(Optional.of(levelOneReplyBy("Lunark")));
        when(userNeo4jRepository.removeLikeFromReply("Mario", "p1")).thenReturn(0L);

        ResponseEntity<Object> response = replyService.unlikeReply("p1", "Mario");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(mongoTemplate, never())
                .findAndModify(any(), any(UpdateDefinition.class), any(), eq(ReviewReply.class));
        verify(notificationService, never()).removeReplyLike(anyString(), anyString());
    }

    @Test
    void unlikeReply_onADeletedReply_isStillAllowedSoTheCounterCanBeCleaned() {
        ReviewReply deleted = likedOnce(levelOneReplyBy("Lunark"));
        deleted.setDeleted(true);
        when(replyRepository.findById("p1")).thenReturn(Optional.of(deleted));
        when(userNeo4jRepository.removeLikeFromReply("Mario", "p1")).thenReturn(1L);
        incrementReturns(deleted);

        assertThat(replyService.unlikeReply("p1", "Mario").getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void unlikeReply_unknownReply_returnsNotFound() {
        when(replyRepository.findById("p1")).thenReturn(Optional.empty());

        assertThat(replyService.unlikeReply("p1", "Mario").getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        verify(userNeo4jRepository, never()).removeLikeFromReply(anyString(), anyString());
    }

    @Test
    void unlikeReply_mongoFailsAfterTheEdgeIsGone_putsTheEdgeBack() {
        when(replyRepository.findById("p1")).thenReturn(Optional.of(levelOneReplyBy("Lunark")));
        when(userNeo4jRepository.removeLikeFromReply("Mario", "p1")).thenReturn(1L);
        when(mongoTemplate.findAndModify(
                        any(Query.class),
                        any(UpdateDefinition.class),
                        any(FindAndModifyOptions.class),
                        eq(ReviewReply.class)))
                .thenThrow(new RuntimeException("mongo down"));

        assertThat(replyService.unlikeReply("p1", "Mario").getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        verify(userNeo4jRepository).addLikeToReply("Mario", "p1");
        verify(notificationService, never()).removeReplyLike(anyString(), anyString());
    }

    @Test
    void getLikedReplyIds_returnsTheIdsFromTheGraphAndEmptyOnFailure() {
        when(userNeo4jRepository.findLikedReplyIds("Mario")).thenReturn(List.of("p1", "p2"));
        assertThat(replyService.getLikedReplyIds("Mario")).containsExactly("p1", "p2");

        doThrow(new RuntimeException("boom")).when(userNeo4jRepository).findLikedReplyIds("Luigi");
        assertThat(replyService.getLikedReplyIds("Luigi")).isEmpty();
    }

    // --- cascate: cancellazione di recensione e di account ---------------------------------

    @Test
    void removeRepliesOfReviews_deletesTheGraphNodesBeforeTheMongoRows() {
        when(replyRepository.findIdsByReviewIdIn(List.of("r1")))
                .thenReturn(
                        List.of(
                                new ReviewReply("p1", "r1", "Lunark", "a", Instant.now()),
                                new ReviewReply("p2", "r1", "Mario", "b", Instant.now())));

        replyService.removeRepliesOfReviews(List.of("r1"));

        // prima Neo4j: se fallisce Mongo e' intatto e si puo' ritentare con gli stessi id
        InOrder order = inOrder(userNeo4jRepository, replyRepository);
        order.verify(userNeo4jRepository).deleteReplyNodesByIdIn(List.of("p1", "p2"));
        order.verify(replyRepository).deleteByReviewIdIn(List.of("r1"));
    }

    @Test
    void removeRepliesOfReviews_nothingToRemove_touchesNoDatabase() {
        when(replyRepository.findIdsByReviewIdIn(List.of("r1"))).thenReturn(List.of());

        replyService.removeRepliesOfReviews(List.of("r1"));
        replyService.removeRepliesOfReviews(List.of());
        replyService.removeRepliesOfReviews(null);

        verify(userNeo4jRepository, never()).deleteReplyNodesByIdIn(any());
        verify(replyRepository, never()).deleteByReviewIdIn(any());
    }

    @Test
    void removeRepliesOfReviews_graphFails_throwsAndLeavesTheMongoRowsInPlace() {
        when(replyRepository.findIdsByReviewIdIn(List.of("r1")))
                .thenReturn(List.of(new ReviewReply("p1", "r1", "Lunark", "a", Instant.now())));
        doThrow(new IllegalStateException("neo4j down"))
                .when(userNeo4jRepository)
                .deleteReplyNodesByIdIn(any());

        assertThatThrownBy(() -> replyService.removeRepliesOfReviews(List.of("r1")))
                .isInstanceOf(IllegalStateException.class);

        verify(replyRepository, never()).deleteByReviewIdIn(any());
    }

    @Test
    void anonymizeUserReplies_softDeletesTheirRepliesAndTheMentionsOfThem() {
        replyService.anonymizeUserReplies("mario");

        ArgumentCaptor<Query> queries = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<UpdateDefinition> updates = ArgumentCaptor.forClass(UpdateDefinition.class);
        verify(mongoTemplate, times(2))
                .updateMulti(queries.capture(), updates.capture(), eq(ReviewReply.class));

        // le sue risposte: segnaposto, senza il nome e senza il testo, ma le righe restano
        assertThat(queries.getAllValues().get(0).getQueryObject().toJson()).contains("mario");
        String own = updates.getAllValues().get(0).getUpdateObject().toJson();
        assertThat(own)
                .contains("\"deleted\": true")
                .contains("\"comment\": \"[deleted]\"")
                .contains("\"username\": \"[deleted]\"");
        // chi gli aveva risposto non porta piu' il suo nome come destinatario
        assertThat(queries.getAllValues().get(1).getQueryObject().toJson())
                .contains("replyToUsername")
                .contains("mario");
        assertThat(updates.getAllValues().get(1).getUpdateObject().toJson())
                .contains("\"replyToUsername\": \"[deleted]\"");
    }

    @Test
    void removeGivenReplyLikes_decrementsTheLikedRepliesOnce() {
        when(userNeo4jRepository.consumeAllLikedReplyIds("mario")).thenReturn(List.of("p1", "p2"));

        replyService.removeGivenReplyLikes("mario");

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate)
                .updateMulti(query.capture(), any(UpdateDefinition.class), eq(ReviewReply.class));
        // mai sotto zero, come per le recensioni
        assertThat(query.getValue().getQueryObject().toJson()).contains("likeCount");
    }

    @Test
    void removeGivenReplyLikes_nothingLeftToConsume_changesNothing() {
        // ritentativo: le relazioni sono gia' state consumate, quindi niente da decrementare
        when(userNeo4jRepository.consumeAllLikedReplyIds("mario")).thenReturn(List.of());

        replyService.removeGivenReplyLikes("mario");

        verify(mongoTemplate, never())
                .updateMulti(any(Query.class), any(UpdateDefinition.class), eq(ReviewReply.class));
    }
}
