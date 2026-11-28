package it.unipi.lsmsd.gamehub.DTO;

import lombok.*;

// corpo di PUT /review/reply/{replyId}: solo il nuovo testo, l'autore lo dice il token
@AllArgsConstructor
@NoArgsConstructor
@Getter
@Setter
@ToString
public class EditReplyRequestDTO {
    private String comment;
}
