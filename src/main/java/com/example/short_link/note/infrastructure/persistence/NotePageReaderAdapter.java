package com.example.short_link.note.infrastructure.persistence;

import static com.example.short_link.note.infrastructure.persistence.NoteSql.heardNote;
import static com.example.short_link.note.infrastructure.persistence.NoteSql.viewer;

import com.example.short_link.common.note.NoteAccessSql;
import com.example.short_link.common.post.PostAccessSql;
import com.example.short_link.common.reply.ReplyPreview;
import com.example.short_link.note.domain.NoteEntity;
import com.example.short_link.note.domain.NoteStats;
import com.example.short_link.note.domain.NoteViewerMarks;
import com.example.short_link.note.domain.SelfReply;
import com.example.short_link.note.domain.repository.NotePageReader;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.query.NativeQuery;
import org.springframework.stereotype.Repository;

@Repository
class NotePageReaderAdapter implements NotePageReader {

  @PersistenceContext private EntityManager em;

  @Override
  public long countReplies(Long noteId, Long viewerId, Collection<Long> leftOut) {
    Query count =
        em.createNativeQuery(
                "SELECT COUNT(*) FROM note n WHERE n.in_reply_to_id = :noteId"
                    + " AND n.reply_hidden_at IS NULL"
                    + heardNote("n")
                    + " AND "
                    + NoteAccessSql.readable("n")
                    + " AND (n.user_id IS NULL OR EXISTS (SELECT 1 FROM users au"
                    + " WHERE au.id = n.user_id AND au.deleted_at IS NULL"
                    + " AND au.username IS NOT NULL))"
                    + (leftOut.isEmpty() ? "" : " AND n.id NOT IN (:leftOut)"))
            .setParameter("noteId", noteId)
            .setParameter("viewer", viewer(viewerId))
            .setParameter("now", Instant.now());
    if (!leftOut.isEmpty()) {
      count.setParameter("leftOut", leftOut);
    }
    return ((Number) count.getSingleResult()).longValue();
  }

  @Override
  public long latestReply(Long noteId) {
    Object latest =
        em.createNativeQuery("SELECT MAX(id) FROM note WHERE in_reply_to_id = :note")
            .setParameter("note", noteId)
            .getSingleResult();
    return latest == null ? 0L : ((Number) latest).longValue();
  }

  @Override
  @SuppressWarnings("unchecked")
  public Map<Long, List<String>> tagsOf(Collection<Long> noteIds) {
    if (noteIds.isEmpty()) {
      return Map.of();
    }
    List<Object[]> rows =
        em.createNativeQuery("SELECT note_id, tag FROM note_tag WHERE note_id IN (:ids)")
            .setParameter("ids", noteIds)
            .unwrap(NativeQuery.class)
            .addScalar("note_id", Long.class)
            .addScalar("tag", String.class)
            .getResultList();
    Map<Long, List<String>> tags = new HashMap<>();
    rows.forEach(
        row -> tags.computeIfAbsent((Long) row[0], id -> new ArrayList<>()).add((String) row[1]));
    return tags;
  }

  @Override
  @SuppressWarnings("unchecked")
  public List<NoteEntity> heardAmong(Collection<Long> ids, Long viewerId) {
    if (ids.isEmpty()) {
      return List.of();
    }
    return em.createNativeQuery(
            "SELECT n.* FROM note n WHERE n.id IN (:ids)" + heardNote("n"), NoteEntity.class)
        .setParameter("ids", ids)
        .setParameter("viewer", viewer(viewerId))
        .setParameter("now", Instant.now())
        .getResultList();
  }

  @Override
  @SuppressWarnings("unchecked")
  public List<ReplyPreview> latestReplies(Collection<Long> noteIds, Long viewerId, int perNote) {
    if (noteIds.isEmpty()) {
      return List.of();
    }
    List<Object[]> rows =
        em.createNativeQuery(
                "SELECT x.in_reply_to_id, x.id, x.user_id, x.username, x.display_name,"
                    + " x.avatar_url, x.body FROM (SELECT n.in_reply_to_id, n.id, n.body,"
                    + " u.id AS user_id, u.username, u.display_name, u.avatar_url, ROW_NUMBER()"
                    + " OVER (PARTITION BY n.in_reply_to_id ORDER BY n.id DESC) AS rn FROM note n"
                    + " JOIN users u ON u.id = n.user_id AND u.deleted_at IS NULL"
                    + " WHERE n.in_reply_to_id IN (:ids) AND n.reply_hidden_at IS NULL AND "
                    + NoteAccessSql.readable("n")
                    + heardNote("n")
                    + ") x WHERE x.rn <= :per ORDER BY x.in_reply_to_id, x.rn DESC")
            .setParameter("ids", noteIds)
            .setParameter("per", perNote)
            .setParameter("viewer", viewer(viewerId))
            .setParameter("now", Instant.now())
            .getResultList();
    List<ReplyPreview> previews = new ArrayList<>(rows.size());
    for (Object[] row : rows) {
      previews.add(
          new ReplyPreview(
              ((Number) row[0]).longValue(),
              ((Number) row[1]).longValue(),
              new ReplyPreview.Author(
                  ((Number) row[2]).longValue(), (String) row[3], (String) row[4], (String) row[5]),
              (String) row[6]));
    }
    return previews;
  }

  // The anchor's parent column is the root itself only to fix the column's type; depth 0 is
  // dropped.
  @Override
  public List<SelfReply> selfReplies(Collection<Long> rootIds, int depth) {
    if (rootIds.isEmpty()) {
      return List.of();
    }
    List<?> rows =
        em.createNativeQuery(
                "WITH RECURSIVE chain (root_id, parent_id, id, user_id, remote_actor_id, depth) AS ("
                    + "SELECT n.id, n.id, n.id, n.user_id, n.remote_actor_id, 0 FROM note n"
                    + " WHERE n.id IN (:ids)"
                    + " UNION ALL SELECT c.root_id, c.id, r.id, r.user_id, r.remote_actor_id,"
                    + " c.depth + 1 FROM note r JOIN chain c ON r.in_reply_to_id = c.id"
                    + " AND r.user_id <=> c.user_id AND r.remote_actor_id <=> c.remote_actor_id"
                    + " WHERE c.depth < :depth)"
                    + " SELECT root_id, parent_id, id FROM chain WHERE depth > 0")
            .setParameter("ids", rootIds)
            .setParameter("depth", depth)
            .getResultList();
    List<SelfReply> replies = new ArrayList<>(rows.size());
    for (Object raw : rows) {
      Object[] cols = (Object[]) raw;
      replies.add(
          new SelfReply(
              ((Number) cols[0]).longValue(),
              ((Number) cols[1]).longValue(),
              ((Number) cols[2]).longValue()));
    }
    return replies;
  }

  private static final String SINCE_COUNTED = "IFNULL(a.created_at > r.counted_at, 0)";

  private static String counted(String noteId) {
    return " LEFT JOIN remote_note_reach r ON r.note_id = " + noteId;
  }

  private static String origin(String kind, String column) {
    return " UNION ALL SELECT note_id, '"
        + kind
        + "', 0, 0, "
        + column
        + " FROM remote_note_reach"
        + " WHERE note_id IN (:ids) AND gone_at IS NULL AND counted_at IS NOT NULL";
  }

  @Override
  public Map<Long, NoteStats> stats(Collection<Long> noteIds) {
    Map<Long, NoteStats> stats = new HashMap<>();
    if (noteIds.isEmpty()) {
      return stats;
    }
    List<?> rows =
        em.createNativeQuery(
                "SELECT s.note_id, s.kind, GREATEST(SUM(s.here), SUM(s.origin) + SUM(s.since))"
                    + " FROM (SELECT a.in_reply_to_id AS note_id, 'REPLY' AS kind, 1 AS here, "
                    + SINCE_COUNTED
                    + " AS since, 0 AS origin FROM note a"
                    + counted("a.in_reply_to_id")
                    + " WHERE a.in_reply_to_id IN (:ids) AND a.reply_hidden_at IS NULL"
                    + " UNION ALL SELECT q.quoted_note_id, 'QUOTE', 1, 0, 0 FROM note x"
                    + " JOIN note q ON q.quoted_note_id = x.id WHERE x.id IN (:ids) AND "
                    + NoteAccessSql.onSideOf("q", "x.room_id")
                    + " UNION ALL SELECT e.note_id, 'QUOTE', 1, 0, 0 FROM note x"
                    + " JOIN post_note_quote e ON e.note_id = x.id"
                    + " JOIN posts p ON p.id = e.post_id WHERE x.id IN (:ids) AND "
                    + PostAccessSql.onSideOf("p", "x.room_id")
                    + " UNION ALL SELECT a.note_id, 'LIKE', 1, "
                    + SINCE_COUNTED
                    + ", 0 FROM note_like a"
                    + counted("a.note_id")
                    + " WHERE a.note_id IN (:ids)"
                    + " UNION ALL SELECT a.note_id, 'REPOST', 1, "
                    + SINCE_COUNTED
                    + ", 0 FROM note_repost a"
                    + counted("a.note_id")
                    + " WHERE a.note_id IN (:ids)"
                    + " UNION ALL SELECT note_id, IF(kind = 'LIKE', 'LIKE', 'REPOST'), 1, 0, 0"
                    + " FROM note_remote_reaction WHERE note_id IN (:ids)"
                    + origin("REPLY", "replies")
                    + origin("LIKE", "likes")
                    + origin("REPOST", "reposts")
                    + ") s GROUP BY s.note_id, s.kind")
            .setParameter("ids", noteIds)
            .getResultList();
    for (Object raw : rows) {
      Object[] cols = (Object[]) raw;
      Long noteId = ((Number) cols[0]).longValue();
      long count = ((Number) cols[2]).longValue();
      NoteStats current = stats.getOrDefault(noteId, NoteStats.NONE);
      stats.put(
          noteId,
          switch (cols[1].toString()) {
            case "REPLY" ->
                new NoteStats(count, current.likes(), current.reposts(), current.quotes());
            case "LIKE" ->
                new NoteStats(current.replies(), count, current.reposts(), current.quotes());
            case "QUOTE" ->
                new NoteStats(current.replies(), current.likes(), current.reposts(), count);
            default -> new NoteStats(current.replies(), current.likes(), count, current.quotes());
          });
    }
    return stats;
  }

  @Override
  public NoteViewerMarks viewerMarks(Long userId, Collection<Long> noteIds) {
    if (userId == null || noteIds.isEmpty()) {
      return NoteViewerMarks.NONE;
    }
    List<?> rows =
        em.createNativeQuery(
                "SELECT note_id, 'LIKE' FROM note_like WHERE user_id = :user AND note_id IN (:ids)"
                    + " UNION ALL SELECT note_id, 'REPOST' FROM note_repost"
                    + " WHERE user_id = :user AND note_id IN (:ids)"
                    + " UNION ALL SELECT note_id, 'BOOKMARK' FROM note_bookmark"
                    + " WHERE user_id = :user AND note_id IN (:ids)"
                    + " UNION ALL SELECT n.id, 'MUTED' FROM note n"
                    + " JOIN note_conversation_mute c"
                    + " ON c.conversation_id = COALESCE(n.conversation_id, n.id)"
                    + " WHERE c.user_id = :user AND n.id IN (:ids)")
            .setParameter("user", userId)
            .setParameter("ids", noteIds)
            .getResultList();
    Set<Long> liked = new HashSet<>();
    Set<Long> reposted = new HashSet<>();
    Set<Long> bookmarked = new HashSet<>();
    Set<Long> muted = new HashSet<>();
    for (Object raw : rows) {
      Object[] cols = (Object[]) raw;
      Long noteId = ((Number) cols[0]).longValue();
      switch (cols[1].toString()) {
        case "LIKE" -> liked.add(noteId);
        case "REPOST" -> reposted.add(noteId);
        case "MUTED" -> muted.add(noteId);
        default -> bookmarked.add(noteId);
      }
    }
    return new NoteViewerMarks(liked, reposted, bookmarked, muted);
  }
}
