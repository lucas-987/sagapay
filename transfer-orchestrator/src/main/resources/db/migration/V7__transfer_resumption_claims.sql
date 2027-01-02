-- Until when the instance resuming the transfer keeps it from the others. Set only while a run works on
-- the transfer, and left set on one that failed, which is then retried once the date has passed.
ALTER TABLE transfers ADD COLUMN resumption_claimed_until TIMESTAMPTZ;
