-- Deleting a listing now only hides it (status 'deleted'), so conversations, reports and exchanges keep their listing.
-- Gold offers can no longer be ended without a sale, and 'archived' was the old soft delete; both become 'deleted'.
INSERT INTO listing_statuses(name) VALUES ('deleted') ON CONFLICT(name) DO NOTHING;
UPDATE listings SET status_id = (SELECT id FROM listing_statuses WHERE name = 'deleted')
WHERE status_id IN (SELECT id FROM listing_statuses WHERE name IN ('archived', 'withdrawn'));
DELETE FROM listing_statuses WHERE name IN ('archived', 'withdrawn');
