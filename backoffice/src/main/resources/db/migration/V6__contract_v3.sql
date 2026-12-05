-- The model v3 part of a hotel's contract (io.mateu.zcbe.projection.ContractV3: audience, pools and
-- uses, positional prices and their rules, derived tariffs, offers with benefits, extras, money,
-- typed penalties), one JSON document per hotel. Short lists edited and published together: a
-- document keeps them as the contracting team states them; the v2 period tables stay relational.
create table contract_v3 (
    hotel_id   bigint primary key references hotel (id) on delete cascade,
    document   text      not null,
    updated_at timestamp not null
);
