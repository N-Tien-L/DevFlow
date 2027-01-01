-- Errors, failed tests and their places that fixed rules took from the full log. It expires with the log.
ALTER TABLE ci_failures ADD COLUMN evidence TEXT;
