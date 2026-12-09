-- A reply kept because a kept note's own server was asked for that note's thread names the note in
-- thread_note_id; a relayed, pulled or trended note keeps it NULL. It is deleted once untouched, as
-- any relayed note, and counts toward no relay's or pull's day.
ALTER TABLE federation_relayed_note
  ADD COLUMN thread_note_id BIGINT NULL,
  ADD KEY idx_federation_relayed_note_thread (thread_note_id);
