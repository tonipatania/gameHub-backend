package it.unipi.lsmsd.gamehub.DTO;

import lombok.*;

// corpo di POST /review/reply: l'autore non c'e' di proposito, lo dice il token. replyToId e'
// facoltativo: la risposta (di qualsiasi livello) a cui si risponde; assente = risposta alla
// recensione.
@AllArgsConstructor
@NoArgsConstructor
@Getter
@Setter
@ToString
public class ReplyRequestDTO {
    private String reviewId;
    private String comment;
    private String replyToId;

    public ReplyRequestDTO(String reviewId, String comment) {
        this(reviewId, comment, null);
    }
}
