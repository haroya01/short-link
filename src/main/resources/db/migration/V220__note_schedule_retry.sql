-- A scheduled note whose publishing ended in an error that is not a refusal (storage or the
-- database answering late or not at all) is tried again instead of being marked failed. attempts
-- counts those errors and retry_at is the earliest the next try may start; the due query skips the
-- row until then. The seventh such error sets failure, as the first one did before. Moving the
-- schedule to a new time clears both. The release before this one neither reads nor writes these
-- columns and keeps working on this schema: its rows get the defaults.
ALTER TABLE note_schedule
  ADD COLUMN attempts INT         NOT NULL DEFAULT 0,
  ADD COLUMN retry_at DATETIME(6) NULL;
