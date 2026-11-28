package it.unipi.lsmsd.gamehub.service;

import it.unipi.lsmsd.gamehub.DTO.ReplyRequestDTO;
import it.unipi.lsmsd.gamehub.model.ReviewReply;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;

public interface IReviewReplyService {
    // 201 con la risposta creata; 400 testo non valido o replyToId di un'altra recensione,
    // 403 risposta diretta a una propria recensione, 404 recensione o replyToId inesistenti.
    // Con replyToId si puo' rispondere anche a se stessi (nel proprio thread): il divieto vale
    // solo per la recensione.
    ResponseEntity<Object> createReply(String username, ReplyRequestDTO request);

    // risposte di primo livello, dalla piu' vecchia alla piu' recente, come in una conversazione
    List<ReviewReply> getReplies(String reviewId);

    // risposte di secondo livello sotto una risposta, dalla piu' vecchia alla piu' recente
    List<ReviewReply> getChildReplies(String parentReplyId);

    // numero di risposte di secondo livello per risposta di primo livello; quelle senza figli
    // mancano dalla mappa
    Map<String, Long> countChildReplies(List<String> parentReplyIds);

    // numero di risposte per recensione, in una sola query; le recensioni senza risposte mancano
    // dalla mappa
    Map<String, Long> countReplies(List<String> reviewIds);

    // solo l'autore della risposta puo' cancellarla
    ResponseEntity<String> deleteReply(String replyId, String username);
}
