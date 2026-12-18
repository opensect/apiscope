"""Documents sync reuse/delete, failure retention, persistence."""

from conftest import make_document, sync_documents, wait_for_state


def test_sync_ready_and_status_shape(make_client, fake):
    client = make_client()
    result = sync_documents(client, [make_document()])
    assert result["retainedDocumentCount"] == 1
    status = wait_for_state(client, "ready")
    assert status["documentCount"] == 1
    assert status["retainedDocumentCount"] == 1
    assert status["chat"]["configured"] is True
    assert status["embedding"]["configured"] is True
    assert status["error"] is None
    assert status["lastIndexedAt"]
    assert status["chat"] == {"provider": "ollama", "model": "llama3.2",
                               "configured": True,
                               "keyConfigured": True,
                               "source": "environment"}
    assert status["embedding"]["model"] == "nomic-embed-text"
    assert fake.count("/api/embed") == 1


def test_sync_reuses_unchanged_and_deletes_missing(make_client, fake):
    client = make_client()
    first = make_document("doc-1")
    second = make_document("doc-2", method="GET", path="/api/users",
                           controller="UserController",
                           summary="List users", body_type="none",
                           body_fields="none")
    sync_documents(client, [first, second])
    wait_for_state(client, "ready")
    assert fake.count("/api/embed") == 2

    changed = make_document("doc-1", summary="Create a payment v2")
    sync_documents(client, [changed])  # doc-2 deleted, doc-1 changed
    status = wait_for_state(client, "ready")
    assert status["documentCount"] == 1
    assert fake.count("/api/embed") == 3  # only the changed doc re-embedded

    sync_documents(client, [changed])  # identical set: verified, no embed
    wait_for_state(client, "ready")
    assert fake.count("/api/embed") == 3


def test_embedding_down_fails_but_retains_for_reindex(make_client, fake):
    client = make_client()
    fake.embed_status = 500
    sync_documents(client, [make_document()])
    status = wait_for_state(client, "failed")
    assert "Embedding failed" in status["error"]
    # Nothing is searchable yet; the synced set is retained for reindex.
    assert status["documentCount"] == 0
    assert status["retainedDocumentCount"] == 1

    fake.embed_status = 200
    response = client.post("/internal/v1/index/reindex")
    assert response.status_code == 202
    wait_for_state(client, "ready")
    assert fake.count("/api/embed") == 2


def test_empty_sync_clears_index(make_client):
    client = make_client()
    sync_documents(client, [make_document()])
    wait_for_state(client, "ready")
    sync_documents(client, [])
    status = wait_for_state(client, "empty")
    assert status["documentCount"] == 0


def test_persistence_across_restart(make_client, tmp_path, fake):
    client = make_client()
    sync_documents(client, [make_document()])
    wait_for_state(client, "ready")
    assert (tmp_path / "store.db").is_file()

    embeds_before = fake.count("/api/embed")
    client.close()  # a real restart: one process owns the DB file
    restarted = make_client()
    status = wait_for_state(restarted, "ready")
    assert status["documentCount"] == 1
    assert fake.count("/api/embed") == embeds_before  # trusted, no re-embed


def test_identity_change_reembeds_retained(make_client, tmp_path, fake):
    client = make_client()
    sync_documents(client, [make_document()])
    wait_for_state(client, "ready")
    embeds_before = fake.count("/api/embed")
    client.close()

    restarted = make_client(env={
        "APISCOPE_LLM_EMBEDDING_MODEL": "mxbai-embed-large"})
    status = wait_for_state(restarted, "ready")
    assert status["documentCount"] == 1
    assert status["embedding"]["model"] == "mxbai-embed-large"
    # Retained document re-embedded under the new identity.
    assert fake.count("/api/embed") == embeds_before + 1


def test_corrupt_store_quarantined(make_client, tmp_path):
    (tmp_path / "store.db").write_bytes(b"not a sqlite database" * 64)
    client = make_client()
    status = wait_for_state(client, "empty")
    assert status["documentCount"] == 0
    assert list(tmp_path.glob("store.db.quarantined-*"))
    # Recovery: a fresh sync works on the recreated DB.
    sync_documents(client, [make_document()])
    assert wait_for_state(client, "ready")["documentCount"] == 1


def test_force_sync_reembeds_unchanged_in_one_job(make_client, fake):
    client = make_client()
    sync_documents(client, [make_document()])
    wait_for_state(client, "ready")
    assert fake.count("/api/embed") == 1
    response = client.post("/internal/v1/documents/sync", json={
        "documents": [make_document()], "fingerprint": None,
        "force": True})
    assert response.status_code == 202
    wait_for_state(client, "ready")
    assert fake.count("/api/embed") == 2  # forced, exactly once more
