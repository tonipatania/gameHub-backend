package it.unipi.lsmsd.gamehub.service;

import it.unipi.lsmsd.gamehub.DTO.ReplyRequestDTO;
import it.unipi.lsmsd.gamehub.model.ReviewReply;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;

public interface IReviewReplyService {
    // 201 con la risposta creata; 400 testo non valido o replyToId di un'altra recensione,
    // 403 risposta diretta a una propria recensione, 404 recensione o replyToId inesistenti,
    // 409 replyToId cancellata.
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

    // solo l'autore puo' cancellarla (403). Cancellazione logica: il testo diventa "[deleted]" e le
    // risposte sotto restano. 404 se non esiste, 409 se e' gia' cancellata
    ResponseEntity<String> deleteReply(String replyId, String username);

    // solo l'autore (403), entro EDIT_WINDOW dalla creazione (403), mai su una cancellata (409).
    // 200 con la risposta aggiornata; 400 testo non valido, 404 inesistente
    ResponseEntity<Object> editReply(String replyId, String username, String comment);

    // like a una risposta altrui: 200 con la risposta aggiornata (anche se il like c'era gia',
    // senza
    // contarlo due volte), 403 sulla propria, 404 inesistente, 409 cancellata. Scrive prima il
    // grafo e poi il contatore su Mongo; se il secondo passo fallisce annulla il primo
    ResponseEntity<Object> likeReply(String replyId, String username);

    // toglie il like (200 con la risposta, anche se non c'era); permesso anche su una cancellata
    // perche' il contatore resti ripulibile
    ResponseEntity<Object> unlikeReply(String replyId, String username);

    // id delle risposte a cui l'utente ha messo like, per marcare i cuori lato client
    List<String> getLikedReplyIds(String username);

    // --- cascate, usate dalla cancellazione di una recensione e di un account. Non rispondono con
    // un ResponseEntity: lanciano se un passo fallisce, cosi' il chiamante non va avanti e
    // l'operazione si puo' ritentare (ogni passo e' idempotente) ---

    // cancella per davvero tutte le risposte (ogni livello) alle recensioni indicate, con i nodi e
    // i like nel grafo. Prima Neo4j e poi Mongo: se il grafo fallisce le righe restano e gli id
    // si ritrovano al tentativo dopo
    void removeRepliesOfReviews(Collection<String> reviewIds);

    // le risposte dell'utente restano come segnaposto anonimo ("[deleted]", congelate) perche'
    // chi ha risposto sotto non perda il contesto; chi le nominava come destinatario non porta
    // piu' il suo nome
    void anonymizeUserReplies(String username);

    // toglie i like che l'utente ha dato alle risposte (grafo e likeCount)
    void removeGivenReplyLikes(String username);
}
