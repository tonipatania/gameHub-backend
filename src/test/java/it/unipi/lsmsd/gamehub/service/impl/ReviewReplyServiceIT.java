package it.unipi.lsmsd.gamehub.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import it.unipi.lsmsd.gamehub.DTO.ReplyRequestDTO;
import it.unipi.lsmsd.gamehub.model.Notification;
import it.unipi.lsmsd.gamehub.model.Review;
import it.unipi.lsmsd.gamehub.model.ReviewReply;
import it.unipi.lsmsd.gamehub.service.IReviewReplyService;
import it.unipi.lsmsd.gamehub.support.IntegrationTestSupport;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

// Il thread a due livelli contro un Mongo vero: le query derivate (parentReplyId nullo), il
// raggruppamento dei conteggi e il destinatario delle notifiche non si vedono con i mock.
class ReviewReplyServiceIT extends IntegrationTestSupport {

    @Autowired private IReviewReplyService replyService;

    private String reviewId;

    @BeforeEach
    void seedReview() {
        Review review = new Review();
        review.setTitle("Hades");
        review.setUsername("Kaistlin");
        review.setComment("Bellissimo");
        reviewId = mongoTemplate.save(review).getId();
    }

    @AfterEach
    void cleanUpExtraCollections() {
        for (String collection : new String[] {"review_replies", "notifications"}) {
            mongoTemplate.getCollection(collection).deleteMany(new org.bson.Document());
        }
    }

    // le risposte si ordinano per createdAt, che Mongo salva al millisecondo
    private ReviewReply reply(String username, String replyToId) throws InterruptedException {
        Thread.sleep(5);
        ResponseEntity<Object> response =
                replyService.createReply(
                        username, new ReplyRequestDTO(reviewId, "ciao", replyToId));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return (ReviewReply) response.getBody();
    }

    private List<String> recipients() {
        return mongoTemplate.findAll(Notification.class).stream()
                .map(Notification::getRecipient)
                .toList();
    }

    @Test
    void thread_twoLevels_keepsTopLevelAndChildrenApartAndNeverGoesDeeper() throws Exception {
        ReviewReply top = reply("Lunark", null);
        ReviewReply child1 = reply("Mario", top.getId());
        // risposta a una risposta di secondo livello: resta sotto lo stesso genitore
        ReviewReply child2 = reply("Luigi", child1.getId());

        assertThat(child2.getParentReplyId()).isEqualTo(top.getId());
        assertThat(child2.getReplyToUsername()).isEqualTo("Mario");

        assertThat(replyService.getReplies(reviewId))
                .extracting(ReviewReply::getId)
                .containsExactly(top.getId());
        assertThat(replyService.getChildReplies(top.getId()))
                .extracting(ReviewReply::getId)
                .containsExactly(child1.getId(), child2.getId());
        assertThat(replyService.countChildReplies(List.of(top.getId(), "none")))
                .isEqualTo(Map.of(top.getId(), 2L));
        // il conteggio della recensione comprende entrambi i livelli
        assertThat(replyService.countReplies(List.of(reviewId))).isEqualTo(Map.of(reviewId, 3L));
    }

    @Test
    void notifications_goToTheAnsweredAuthorOnly() throws Exception {
        ReviewReply top = reply("Lunark", null);
        ReviewReply child = reply("Mario", top.getId());
        reply("Luigi", child.getId());

        // diretta -> autore della recensione; a Lunark -> Lunark; a Mario -> Mario. Mai due volte
        // l'autore della recensione per le risposte annidate.
        assertThat(recipients()).containsExactlyInAnyOrder("Kaistlin", "Lunark", "Mario");
    }

    @Test
    void selfReplyRules_ownReviewForbidden_butOwnThreadAllowed() throws Exception {
        ReviewReply top = reply("Lunark", null);

        ResponseEntity<Object> direct =
                replyService.createReply("Kaistlin", new ReplyRequestDTO(reviewId, "io", null));
        assertThat(direct.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // l'autore della recensione puo' rispondere a chi gli ha risposto...
        ReviewReply answer = reply("Kaistlin", top.getId());
        assertThat(answer.getReplyToUsername()).isEqualTo("Lunark");
        // ...e chi ha risposto puo' continuare il proprio thread, anche rispondendo a se stesso
        ReviewReply own = reply("Lunark", top.getId());
        assertThat(own.getReplyToUsername()).isEqualTo("Lunark");

        // notifiche: Kaistlin (risposta diretta di Lunark) e Lunark (risposta di Kaistlin);
        // la risposta di Lunark a se stesso non notifica nessuno
        assertThat(recipients()).containsExactlyInAnyOrder("Kaistlin", "Lunark");
    }

    @Test
    void softDelete_keepsTheThreadAndFreezesTheDeletedReply() throws Exception {
        ReviewReply top = reply("Lunark", null);
        ReviewReply child = reply("Mario", top.getId());

        assertThat(replyService.deleteReply(top.getId(), "Lunark").getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // la riga c'e' ancora, come segnaposto, e il figlio resta sotto di lei
        List<ReviewReply> topLevel = replyService.getReplies(reviewId);
        assertThat(topLevel).hasSize(1);
        assertThat(topLevel.get(0).isDeleted()).isTrue();
        assertThat(topLevel.get(0).getComment()).isEqualTo("[deleted]");
        assertThat(replyService.getChildReplies(top.getId()))
                .extracting(ReviewReply::getId)
                .containsExactly(child.getId());
        assertThat(replyService.countChildReplies(List.of(top.getId())))
                .isEqualTo(Map.of(top.getId(), 1L));
        // la notifica che la riguardava sparisce, quella del figlio (a Lunark) no
        assertThat(mongoTemplate.findAll(Notification.class))
                .extracting(Notification::getReplyId)
                .doesNotContain(top.getId());

        // congelata: niente risposte, modifiche o seconda cancellazione
        assertThat(
                        replyService
                                .createReply(
                                        "Luigi", new ReplyRequestDTO(reviewId, "ciao", top.getId()))
                                .getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(replyService.editReply(top.getId(), "Lunark", "nuovo").getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(replyService.deleteReply(top.getId(), "Lunark").getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void edit_insideTheWindow_updatesTextAndNotificationExcerpt_butNotAfterIt() throws Exception {
        ReviewReply top = reply("Lunark", null);

        ResponseEntity<Object> edited = replyService.editReply(top.getId(), "Lunark", "Corretto");
        assertThat(edited.getStatusCode()).isEqualTo(HttpStatus.OK);
        ReviewReply stored = mongoTemplate.findById(top.getId(), ReviewReply.class);
        assertThat(stored.getComment()).isEqualTo("Corretto");
        assertThat(stored.getEditedAt()).isNotNull();
        assertThat(mongoTemplate.findAll(Notification.class))
                .extracting(Notification::getExcerpt)
                .containsExactly("Corretto");

        // una risposta piu' vecchia di 15 minuti non si modifica piu'
        stored.setCreatedAt(stored.getCreatedAt().minus(Duration.ofMinutes(16)));
        mongoTemplate.save(stored);
        assertThat(replyService.editReply(top.getId(), "Lunark", "Troppo tardi").getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(mongoTemplate.findById(top.getId(), ReviewReply.class).getComment())
                .isEqualTo("Corretto");
        assertThat(replyService.editReply(top.getId(), "Kaistlin", "Mio").getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }
}
