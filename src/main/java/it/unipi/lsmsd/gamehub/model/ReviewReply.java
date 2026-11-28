package it.unipi.lsmsd.gamehub.model;

import java.time.Instant;
import lombok.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

// risposta di un utente a una recensione altrui. Sta in una collezione a parte e non dentro la
// Review: le recensioni vengono copiate (embedded) nei documenti Game, e tenere li' anche le
// risposte le farebbe divergere a ogni scrittura. Il thread ha due livelli: le risposte di primo
// livello (parentReplyId null) rispondono alla recensione, quelle di secondo livello stanno sotto
// una risposta di primo livello; rispondere a una di secondo livello non crea un terzo livello,
// finisce sotto lo stesso genitore e si rivolge all'autore di quella risposta (replyToUsername).
@AllArgsConstructor
@NoArgsConstructor
@Getter
@Setter
@ToString
@Document(collection = "review_replies")
@CompoundIndex(name = "reviewId_createdAt", def = "{'reviewId': 1, 'createdAt': 1}")
public class ReviewReply {
    @Id private String id;

    @Field("reviewId")
    private String reviewId;

    @Field("username")
    private String username;

    @Field("comment")
    private String comment;

    @Field("createdAt")
    private Instant createdAt;

    // risposta di primo livello sotto cui sta questa; null per quelle di primo livello
    @Field("parentReplyId")
    @Indexed
    private String parentReplyId;

    // autore della risposta a cui si risponde (anche di secondo livello); null se si risponde
    // direttamente alla recensione. E' anche chi riceve la notifica.
    @Field("replyToUsername")
    private String replyToUsername;

    // cancellata dall'autore: la riga resta (con testo segnaposto) cosi' le risposte sotto di lei
    // mantengono il contesto. Una risposta cancellata e' congelata: niente modifiche, risposte o
    // like
    @Field("deleted")
    private boolean deleted;

    // ultima modifica del testo; null se non e' mai stata modificata (serve al badge "(edited)")
    @Field("editedAt")
    private Instant editedAt;

    // contatore dei like; chi ha messo like vive nel grafo (UserNeo4j -[:LIKE]-> ReplyNeo4j),
    // come per le recensioni. Il nodo ReplyNeo4j nasce al primo like (MERGE), non alla creazione
    // della risposta: cosi' non c'e' una seconda scrittura su Neo4j per ogni risposta e quelle
    // vecchie funzionano senza backfill.
    @Field("likeCount")
    private int likeCount;

    public ReviewReply(
            String id,
            String reviewId,
            String username,
            String comment,
            Instant createdAt,
            String parentReplyId,
            String replyToUsername) {
        this(
                id,
                reviewId,
                username,
                comment,
                createdAt,
                parentReplyId,
                replyToUsername,
                false,
                null,
                0);
    }

    public ReviewReply(
            String id, String reviewId, String username, String comment, Instant createdAt) {
        this(id, reviewId, username, comment, createdAt, null, null);
    }
}
