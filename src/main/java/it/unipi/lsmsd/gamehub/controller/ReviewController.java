package it.unipi.lsmsd.gamehub.controller;

import it.unipi.lsmsd.gamehub.DTO.EditReplyRequestDTO;
import it.unipi.lsmsd.gamehub.DTO.ReplyRequestDTO;
import it.unipi.lsmsd.gamehub.DTO.ReviewDTO;
import it.unipi.lsmsd.gamehub.model.Review;
import it.unipi.lsmsd.gamehub.model.ReviewReply;
import it.unipi.lsmsd.gamehub.service.IActivityService;
import it.unipi.lsmsd.gamehub.service.IReviewNeo4jService;
import it.unipi.lsmsd.gamehub.service.IReviewReplyService;
import it.unipi.lsmsd.gamehub.service.IReviewService;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RequestMapping("review")
@RestController
@Slf4j
public class ReviewController {
    @Autowired private IReviewService review2Service;

    @Autowired private IReviewNeo4jService reviewNeo4jService;
    @Autowired private IActivityService activityService;
    @Autowired private IReviewReplyService replyService;

    /*Postman parameters
    {
        "title":"BARRIER X",
            "username":"Kaistlin",
            "comment":"Amazing",
            "userScore":8
    }*/
    @PostMapping("/gameSelected/create")
    public ResponseEntity<String> createGame(
            @AuthenticationPrincipal String username, @RequestBody ReviewDTO reviewDTO) {
        // l'autore della review e' sempre l'utente autenticato: un username diverso nel body
        // permetterebbe di pubblicare recensioni a nome di chiunque
        reviewDTO.setUsername(username);
        // creo review in mongo
        Review review = review2Service.createReview(reviewDTO);
        if (review == null) {
            log.error("Errore nella creazione della review per il gioco {}", reviewDTO.getTitle());
            return new ResponseEntity<>("error in review creation", HttpStatus.OK);
        }
        // creo su neo4j
        ResponseEntity<String> response = reviewNeo4jService.createReview(review.getId());
        if (response.getStatusCode() == HttpStatus.CREATED) {
            // registrata solo ora che la review esiste in entrambi gli store: se la review viene
            // poi rollbackata sotto (Neo4j fallito) non deve comparire nel feed
            activityService.recordReview(
                    reviewDTO.getUsername(),
                    reviewDTO.getTitle(),
                    review.getId(),
                    reviewDTO.getUserScore());
            return response;
        }
        // cancellare review in mongo
        log.error(
                "Creazione della review {} fallita in Neo4j, rollback del documento Mongo",
                review.getId());
        return review2Service.deleteReview(review.getId());
    }

    @DeleteMapping("/reviewSelected/delete/{userId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<String> deleteGame(
            @PathVariable String userId, @RequestParam String reviewId) {
        // cancello su mongo
        ResponseEntity<String> responseEntity = review2Service.deleteReview(reviewId);
        if (responseEntity.getStatusCode() != HttpStatus.OK) {
            return responseEntity;
        }
        // cancello anche in neo4j
        return reviewNeo4jService.removeReview(reviewId);
    }

    // risposta a una recensione altrui o a un'altra risposta (replyToId): l'autore e' sempre
    // l'utente del token e non si puo' rispondere alla propria recensione (403), mentre si puo'
    // rispondere a una risposta, anche propria
    @PostMapping("/reply")
    public ResponseEntity<Object> createReply(
            @AuthenticationPrincipal String username, @RequestBody ReplyRequestDTO request) {
        return replyService.createReply(username, request);
    }

    // recensioni vere di un gioco, piu' votate per prime, paginate. Sostituisce l'elenco embedded
    // in Game.reviews, che nel dump contiene una recensione segnaposto vuota per ogni gioco senza
    // recensioni (82k giochi) e si ferma alle prime 20.
    @GetMapping("/game")
    public ResponseEntity<Page<Review>> getGameReviews(
            @RequestParam String title,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(review2Service.getGameReviews(title, page, size));
    }

    // una singola recensione: la pagina del gioco ne mostra solo le piu' votate, quindi chi arriva
    // da una notifica potrebbe puntare a una che non e' tra quelle caricate
    @GetMapping("/{id}")
    public ResponseEntity<Review> getReview(@PathVariable String id) {
        return review2Service
                .getReview(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/replies")
    public ResponseEntity<List<ReviewReply>> getReplies(@RequestParam String reviewId) {
        return ResponseEntity.ok(replyService.getReplies(reviewId));
    }

    // risposte di secondo livello sotto una risposta di primo livello
    @GetMapping("/replies/children")
    public ResponseEntity<List<ReviewReply>> getChildReplies(@RequestParam String replyId) {
        return ResponseEntity.ok(replyService.getChildReplies(replyId));
    }

    // "N risposte" sotto ogni risposta di primo livello, in una sola chiamata
    @GetMapping("/replies/children/counts")
    public ResponseEntity<Map<String, Long>> getChildReplyCounts(@RequestParam List<String> ids) {
        return ResponseEntity.ok(replyService.countChildReplies(ids));
    }

    // conteggi per un gruppo di recensioni in una sola chiamata: la pagina di un gioco mostra
    // "N risposte" su ogni card senza scaricare i thread
    @GetMapping("/replies/counts")
    public ResponseEntity<Map<String, Long>> getReplyCounts(@RequestParam List<String> ids) {
        return ResponseEntity.ok(replyService.countReplies(ids));
    }

    // id delle risposte a cui l'utente del token ha messo like: serve a marcare i cuori
    @GetMapping("/replies/liked")
    public ResponseEntity<List<String>> getLikedReplyIds(@AuthenticationPrincipal String username) {
        return ResponseEntity.ok(replyService.getLikedReplyIds(username));
    }

    // like a una risposta altrui (403 sulla propria, 409 se cancellata); risponde con la risposta
    // aggiornata, cosi' il client ha subito il likeCount nuovo
    @PostMapping("/reply/{replyId}/like")
    public ResponseEntity<Object> likeReply(
            @AuthenticationPrincipal String username, @PathVariable String replyId) {
        return replyService.likeReply(replyId, username);
    }

    @DeleteMapping("/reply/{replyId}/like")
    public ResponseEntity<Object> unlikeReply(
            @AuthenticationPrincipal String username, @PathVariable String replyId) {
        return replyService.unlikeReply(replyId, username);
    }

    // modifica del testo di una propria risposta, entro 15 minuti e mai se cancellata
    @PutMapping("/reply/{replyId}")
    public ResponseEntity<Object> editReply(
            @AuthenticationPrincipal String username,
            @PathVariable String replyId,
            @RequestBody EditReplyRequestDTO request) {
        return replyService.editReply(replyId, username, request.getComment());
    }

    // cancellazione logica: la risposta resta come "[deleted]" per non spezzare il thread
    @DeleteMapping("/reply/{replyId}")
    public ResponseEntity<String> deleteReply(
            @AuthenticationPrincipal String username, @PathVariable String replyId) {
        return replyService.deleteReply(replyId, username);
    }
}
