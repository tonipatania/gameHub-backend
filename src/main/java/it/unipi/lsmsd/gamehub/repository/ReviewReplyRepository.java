package it.unipi.lsmsd.gamehub.repository;

import it.unipi.lsmsd.gamehub.model.ReviewReply;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface ReviewReplyRepository extends MongoRepository<ReviewReply, String> {
    // solo il primo livello: le risposte di secondo livello si caricano a parte
    List<ReviewReply> findByReviewIdAndParentReplyIdIsNullOrderByCreatedAtAsc(
            String reviewId, Pageable pageable);

    List<ReviewReply> findByParentReplyIdOrderByCreatedAtAsc(
            String parentReplyId, Pageable pageable);

    // solo gli _id: servono a ripulire il grafo prima di cancellare le righe
    @Query(value = "{ 'reviewId': { $in: ?0 } }", fields = "{ '_id': 1 }")
    List<ReviewReply> findIdsByReviewIdIn(Collection<String> reviewIds);

    void deleteByReviewIdIn(Collection<String> reviewIds);
}
