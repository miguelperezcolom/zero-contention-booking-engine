-- Tariff editor: a rate plan and everything that prices it is edited as one unit, kept as a draft
-- until it is published. Publishing bumps the hotel's contract version (the snapshot version).

alter table hotel add column contract_version bigint not null default 0;

create table tariff_draft (
    rate_plan_id bigint primary key references rate_plan (id) on delete cascade,
    body         text      not null,   -- the whole tariff, JSON
    saved_at     timestamp not null
);
