-- Whether the account's own profile says #nobot, read each time its actor document is fetched. An
-- account fetched before this column says FALSE until it is fetched again.
ALTER TABLE federation_remote_actor
  ADD COLUMN no_bot BOOLEAN NOT NULL DEFAULT FALSE;
