-- Ids and key hashes are 32-byte SHA3-256 digests, bond ids are 16 random bytes.

create table accounts (
    id             bytea primary key,
    public_key     bytea not null,
    kem_public_key bytea not null,
    frozen         boolean not null default false,
    created_at     timestamptz not null default now()
);

-- Every payment that brought real money in. payment_ref is unique so the same card
-- or wallet payment can never be minted twice.
create table loads (
    id          bigserial primary key,
    account_id  bytea not null references accounts (id),
    amount      bigint not null check (amount > 0),
    currency    char(3) not null,
    payment_ref text not null unique,
    created_at  timestamptz not null default now()
);

-- One row per bond, holding the longest valid chain we have seen for it. "owner" is the
-- key hash at the end of that chain, which may belong to someone who hasn't registered.
create table bonds (
    id          bytea primary key,
    amount      bigint not null check (amount > 0),
    currency    char(3) not null,
    issued_at   timestamptz not null,
    expires_at  timestamptz not null,
    minted_for  bytea not null references accounts (id),
    owner       bytea not null,
    hops        smallint not null,
    chain       bytea not null,
    updated_at  timestamptz not null default now(),
    retired_at  timestamptz
);

create index bonds_live_by_owner on bonds (owner) where retired_at is null;
create index bonds_expiring on bonds (expires_at) where retired_at is null;

create table double_spends (
    id                bigserial primary key,
    bond_id           bytea not null references bonds (id),
    hop_index         smallint not null,
    cheater           bytea not null,
    conflicting_chain bytea not null,
    detected_at       timestamptz not null default now(),
    unique (bond_id, hop_index)
);

create index double_spends_cheater on double_spends (cheater);
