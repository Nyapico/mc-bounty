#!/usr/bin/env python3
"""Validated operator import, never invoked by the Minecraft plugin or auto-scheduler.
Default is offline validation. --apply writes only the separately reviewed dedicated schema.
Credentials are environment-only and errors do not print connector exception messages.
"""
import argparse, datetime as dt, hashlib, json, os, sys, uuid

def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":")).encode()

def read_epochs(allowed, server, args):
    """SELECT-only inspection of the exact reviewed pair; never calls apply or repairs data.

    Returns the fixed v1 eight-key evidence envelope. UUIDs are canonical strings,
    previous epochs must allow a representable +1 reset, and unknown/malformed
    schema, instance identity or rows are rejected. Credentials never enter output.
    """
    if not isinstance(allowed, (set, frozenset)) or len(allowed) != 2:
        raise ValueError("exact two reviewed world UUIDs required")
    def checked_uuid(value):
        try:
            parsed = uuid.UUID(value) if type(value) is str else None
        except (ValueError, TypeError, AttributeError):
            parsed = None
        if parsed is None or parsed.int == 0 or str(parsed) != value:
            raise ValueError("canonical nonzero UUID required")
        return value
    worlds = sorted(checked_uuid(value) for value in allowed)
    server = checked_uuid(server)
    schema = os.environ.get("DOMBOUNTY_DB_SCHEMA", "")
    reviewed = getattr(args, "reviewed_schema", None)
    if (type(reviewed) is not str or schema != reviewed or not 1 <= len(schema) <= 64
            or any(ord(char) < 32 for char in schema)
            or schema.lower() in {"mysql", "sys", "information_schema", "performance_schema"}):
        raise ValueError("dedicated schema review mismatch")
    try:
        import pymysql
        host = os.environ["DOMBOUNTY_DB_HOST"]
        port = int(os.environ.get("DOMBOUNTY_DB_PORT", "3306"))
        if not host or not 1 <= port <= 65535:
            raise ValueError("invalid reviewed endpoint")
        connection = pymysql.connect(host=host, port=port,
            user=os.environ["DOMBOUNTY_DB_USER"], password=os.environ["DOMBOUNTY_DB_PASSWORD"],
            database=schema, autocommit=True, connect_timeout=2, read_timeout=3,
            write_timeout=3, charset="utf8mb4")
        try:
            with connection.cursor() as cursor:
                cursor.execute("SELECT DATABASE(), @@server_uuid")
                identity = cursor.fetchone()
                if not identity or len(identity) != 2 or identity[0] != schema:
                    raise ValueError("selected database mismatch")
                database_uuid = checked_uuid(identity[1])
                cursor.execute("SELECT TABLE_TYPE,ENGINE FROM information_schema.TABLES "
                    "WHERE TABLE_SCHEMA=%s AND TABLE_NAME=%s", (schema, "bounty_world_epoch"))
                tables = cursor.fetchall()
                if len(tables) != 1 or tuple(tables[0]) != ("BASE TABLE", "InnoDB"):
                    raise ValueError("canonical InnoDB base table required")
                cursor.execute("SELECT COLUMN_NAME,DATA_TYPE,IS_NULLABLE,CHARACTER_MAXIMUM_LENGTH,COLUMN_KEY,COLUMN_TYPE "
                    "FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=%s AND TABLE_NAME=%s ORDER BY ORDINAL_POSITION",
                    (schema, "bounty_world_epoch"))
                columns = [tuple(row) for row in cursor.fetchall()]
                expected = [
                    ("world_uuid", "char", "NO", 36, "PRI", "char(36)"),
                    ("server_uuid", "char", "NO", 36, "", "char(36)"),
                    ("reset_epoch", "bigint", "NO", None, "", "bigint"),
                    ("enabled", "tinyint", "NO", None, "", "tinyint(1)"),
                    ("not_before", "datetime", "NO", None, "", "datetime(3)"),
                    ("receipt_run_key", "varchar", "YES", 128, "", "varchar(128)"),
                ]
                if columns != expected:
                    raise ValueError("canonical epoch schema mismatch")
                # One nonlocking SELECT reads both generations in the same InnoDB statement snapshot.
                cursor.execute("SELECT world_uuid,server_uuid,reset_epoch,enabled,not_before,receipt_run_key,"
                    "@@server_uuid,UTC_TIMESTAMP(3) FROM bounty_world_epoch "
                    "WHERE world_uuid IN (%s,%s) ORDER BY world_uuid", tuple(worlds))
                rows = cursor.fetchall()
                if len(rows) != 2:
                    raise ValueError("exact reviewed epoch pair is absent")
                previous = {}; evidence_rows = []; queried = None
                for row in rows:
                    if len(row) != 8:
                        raise ValueError("epoch row shape mismatch")
                    world, source, epoch, enabled, not_before, run_key, instance, observed = row
                    world = checked_uuid(world)
                    if world not in allowed or world in previous or checked_uuid(source) != server:
                        raise ValueError("world/server identity mismatch")
                    if type(epoch) is not int or not 0 <= epoch < 2**63-1:
                        raise ValueError("epoch does not permit a valid next generation")
                    if type(enabled) is not int or enabled not in (0, 1):
                        raise ValueError("world gate type mismatch")
                    if type(not_before) is not dt.datetime or not_before.tzinfo is not None:
                        raise ValueError("canonical UTC datetime column required")
                    if run_key is not None and (type(run_key) is not str or not 1 <= len(run_key) <= 128
                            or any(ord(char) < 32 for char in run_key)):
                        raise ValueError("epoch run identity is malformed")
                    if checked_uuid(instance) != database_uuid or type(observed) is not dt.datetime or observed.tzinfo is not None:
                        raise ValueError("query instance/time identity mismatch")
                    observed = observed.replace(tzinfo=dt.timezone.utc).isoformat()
                    if queried is not None and observed != queried:
                        raise ValueError("world pair did not share a query snapshot")
                    queried = observed; previous[world] = epoch
                    evidence_rows.append({"world_uuid": world, "server_uuid": source, "reset_epoch": epoch,
                        "enabled": enabled, "not_before": not_before.replace(tzinfo=dt.timezone.utc).isoformat(),
                        "run_key_sha256": hashlib.sha256(run_key.encode()).hexdigest() if run_key is not None else None})
                if set(previous) != allowed:
                    raise ValueError("reviewed world pair identity mismatch")
                digest = lambda value: hashlib.sha256(canonical(value)).hexdigest()
                endpoint = digest({"host": host, "port": port})
                return {"version": 1, "server_uuid": server, "previous_epochs": previous,
                    "both_rows_found": True, "schema_verified": True, "queried_at": queried,
                    "primary_identity_sha256": digest({"endpoint_sha256": endpoint, "schema": schema,
                        "table": "bounty_world_epoch", "database_server_uuid": database_uuid}),
                    "primary_schema_evidence": {"schema": schema, "table": "bounty_world_epoch", "engine": "InnoDB",
                        "database_server_uuid": database_uuid, "columns_sha256": digest(columns),
                        "rows_sha256": digest(evidence_rows)}}
        finally:
            connection.close()
    except Exception as error:
        # Connector errors can include usernames/URLs. Surface only their safe classification.
        raise RuntimeError("Read-only epoch inspection rejected (" + type(error).__name__ + ")") from None

def validate(raw, phase, allowed, server):
    if raw.get("version") != 1 or str(uuid.UUID(raw["server_uuid"])) != server:
        raise ValueError("receipt version/server mismatch")
    key=raw.get("run_key", "")
    if not isinstance(key,str) or not key or len(key)>128 or any(ord(c)<32 for c in key):
        raise ValueError("invalid run_key")
    rows=raw.get("worlds", [])
    if len(rows)!=2 or {str(uuid.UUID(r["world_uuid"])) for r in rows}!=allowed:
        raise ValueError("receipt must name the exact two reviewed worlds")
    for row in rows:
        prior=row.get("previous_epoch")
        if type(prior) is not int or not 0<=prior<2**63-1:
            raise ValueError("invalid previous_epoch")
        if phase=="commit" and (type(row.get("reset_epoch")) is not int or row["reset_epoch"]!=prior+1):
            raise ValueError("epoch must advance by exactly one")
    if phase=="abort" and raw.get("commit_intent_absent") is not True:
        raise ValueError("abort is forbidden after commit intent")
    if phase in ("commit","abort"):
        stamp=dt.datetime.fromisoformat(raw["committed_at" if phase=="commit" else "aborted_at"].replace("Z", "+00:00"))
        if stamp.tzinfo is None or stamp.utcoffset()!=dt.timedelta(0) or stamp>dt.datetime.now(dt.timezone.utc)+dt.timedelta(seconds=5):
            raise ValueError("committed_at must be a nonfuture UTC timestamp")
    return hashlib.sha256(canonical(raw)).hexdigest()

def apply(raw,phase,digest,args):
    import pymysql
    # Exact schema guard: grants should deny all other schemas and server data.
    schema=os.environ["DOMBOUNTY_DB_SCHEMA"]
    if schema!=args.reviewed_schema or not schema or schema.lower() in {"mysql","sys","information_schema","performance_schema"}:
        raise ValueError("dedicated schema review mismatch")
    connection=pymysql.connect(host=os.environ["DOMBOUNTY_DB_HOST"],port=int(os.environ.get("DOMBOUNTY_DB_PORT","3306")),user=os.environ["DOMBOUNTY_DB_USER"],password=os.environ["DOMBOUNTY_DB_PASSWORD"],database=schema,autocommit=False,connect_timeout=2,read_timeout=3,write_timeout=3,charset="utf8mb4")
    try:
        with connection.cursor() as cursor:
            cursor.execute("SET SESSION time_zone = '+00:00'")
            cursor.execute("SET SESSION innodb_lock_wait_timeout = 2")
            # Same lock order as reserve/confirm: worlds, then receipts. UUID order prevents reverse locks.
            locked_worlds={}
            for row in sorted(raw["worlds"],key=lambda r:r["world_uuid"]):
                cursor.execute("SELECT server_uuid,reset_epoch,receipt_run_key,enabled FROM bounty_world_epoch WHERE world_uuid=%s FOR UPDATE",(row["world_uuid"],))
                current=cursor.fetchone()
                locked_worlds[row["world_uuid"]]=current
                if not current or current[0]!=raw["server_uuid"]:
                    raise ValueError("unregistered world/server")
                if phase=="prepare":
                    if current[1]!=row["previous_epoch"] or (current[2] and current[2]!=raw["run_key"]):
                        # A prior COMMITTED run may be succeeded only with its current epoch.
                        cursor.execute("SELECT phase FROM bounty_reset_receipt WHERE run_key=%s",(current[2],))
                        old=cursor.fetchone()
                        if current[1]!=row["previous_epoch"] or not old or old[0] not in ("COMMITTED","ABORTED"):
                            raise ValueError("epoch/previous run mismatch")
                elif phase=="commit" and (current[1] not in (row["previous_epoch"],row["reset_epoch"]) or current[2]!=raw["run_key"] or current[3]):
                    raise ValueError("commit requires the same prepared run with gate closed")
                elif phase=="abort" and (current[1]!=row["previous_epoch"] or current[2]!=raw["run_key"] or current[3]):
                    raise ValueError("abort requires unchanged epochs and the prepared closed gate")
            cursor.execute("SELECT payload_hash,phase,server_uuid FROM bounty_reset_receipt WHERE run_key=%s FOR UPDATE",(raw["run_key"],))
            existing=cursor.fetchone()
            expected_phase={"prepare":"PREPARED","commit":"COMMITTED","abort":"ABORTED"}[phase]
            if existing and existing[1]==expected_phase:
                if existing[0]!=digest or existing[2]!=raw["server_uuid"]:
                    raise ValueError("same run_key with conflicting payload")
                for row in raw["worlds"]:
                    current=locked_worlds[row["world_uuid"]]
                    expected_epoch=row["reset_epoch"] if phase=="commit" else row["previous_epoch"]
                    if current[1]!=expected_epoch or current[2]!=raw["run_key"] or current[3]:
                        raise ValueError("duplicate ACK postconditions do not match durable world gates")
                connection.commit()
                return {"version":1,"run_key":raw["run_key"],"phase":expected_phase,"payload_hash":digest,"duplicate":True}
            if phase=="prepare":
                if existing: raise ValueError("already committed run_key cannot be prepared again")
                for row in raw["worlds"]:
                    cursor.execute("UPDATE bounty_world_epoch SET enabled=FALSE,receipt_run_key=%s WHERE world_uuid=%s",(raw["run_key"],row["world_uuid"]))
                    cursor.execute("UPDATE bounty_source_receipt SET status='UNKNOWN' WHERE world_uuid=%s AND status='RESERVED'",(row["world_uuid"],))
                cursor.execute("INSERT INTO bounty_reset_receipt(run_key,server_uuid,payload_hash,phase,received_at) VALUES(%s,%s,%s,'PREPARED',CURRENT_TIMESTAMP(3))",(raw["run_key"],raw["server_uuid"],digest))
            elif phase=="abort":
                if not existing or existing[1]!="PREPARED" or existing[2]!=raw["server_uuid"]:
                    raise ValueError("only pre-commit PREPARED runs can abort")
                cursor.execute("UPDATE bounty_reset_receipt SET payload_hash=%s,phase='ABORTED',received_at=CURRENT_TIMESTAMP(3) WHERE run_key=%s",(digest,raw["run_key"]))
                # World gates stay closed and epochs stay unchanged. No automatic re-enable.
            else:
                if not existing or existing[1]!="PREPARED" or existing[2]!=raw["server_uuid"]:
                    raise ValueError("no durable PREPARE acknowledgement")
                for row in raw["worlds"]:
                    cursor.execute("SELECT reset_epoch FROM bounty_world_epoch WHERE world_uuid=%s",(row["world_uuid"],))
                    if cursor.fetchone()[0]!=row["previous_epoch"]:raise ValueError("partially committed receipt")
                    cursor.execute("UPDATE bounty_world_epoch SET reset_epoch=%s,enabled=FALSE WHERE world_uuid=%s",(row["reset_epoch"],row["world_uuid"]))
                cursor.execute("UPDATE bounty_reset_receipt SET payload_hash=%s,phase='COMMITTED',received_at=CURRENT_TIMESTAMP(3) WHERE run_key=%s",(digest,raw["run_key"]))
            connection.commit()
            return {"version":1,"run_key":raw["run_key"],"phase":expected_phase,"payload_hash":digest,"duplicate":False}
    except BaseException:
        connection.rollback()
        raise
    finally:
        connection.close()

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase",choices=("prepare","commit","abort"));parser.add_argument("receipt")
    parser.add_argument("--world",action="append",required=True);parser.add_argument("--server",required=True)
    parser.add_argument("--apply",action="store_true");parser.add_argument("--reviewed-schema");parser.add_argument("--before-commit-intent-confirmed",action="store_true")
    args=parser.parse_args()
    try:
        allowed={str(uuid.UUID(w)) for w in args.world}
        if len(allowed)!=2:raise ValueError("exact two allowed world UUIDs required")
        server=str(uuid.UUID(args.server))
        with open(args.receipt,encoding="utf-8") as f:raw=json.load(f)
        digest=validate(raw,args.phase,allowed,server)
        if args.apply:
            if not args.reviewed_schema:raise ValueError("--apply requires the reviewed dedicated schema")
            if args.phase=="abort" and not args.before_commit_intent_confirmed:raise ValueError("abort requires verified absence of commit intent")
            result=apply(raw,args.phase,digest,args)
        else:result={"valid":True,"applied":False,"payload_hash":digest}
        print(json.dumps(result,ensure_ascii=False))
        return 0
    except Exception as error:
        print("World epoch import failed: "+type(error).__name()+"; no automatic replay/rollback. Check local protected evidence.",file=sys.stderr)
        return 1
if __name__=="__main__":raise SystemExit(main())
