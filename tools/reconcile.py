#!/usr/bin/env python3
"""Operator reconciliation evidence importer. This tool never pays money or awards progress.
All target DomBounty instances must be quiesced before --apply. Default validates offline.
"""
import argparse,datetime as dt,hashlib,json,os,re,sys,uuid

def validate(raw):
    if raw.get("version")!=1 or raw.get("kind") not in ("claim","source"):
        raise ValueError("receipt version/kind")
    uuid.UUID(raw["server_uuid"])
    if not re.fullmatch(r"[0-9a-f]{64}",raw.get("evidence_sha256","")):
        raise ValueError("evidence hash required")
    actor=raw.get("actor","")
    if not isinstance(actor,str) or not actor or len(actor)>128 or any(ord(c)<32 for c in actor):raise ValueError("actor")
    stamp=dt.datetime.fromisoformat(raw["recorded_at"].replace("Z","+00:00"))
    if stamp.tzinfo is None or stamp.utcoffset()!=dt.timedelta(0) or stamp>dt.datetime.now(dt.timezone.utc)+dt.timedelta(seconds=5):raise ValueError("recorded_at")
    if len(raw.get("provider_reference",""))>128:raise ValueError("provider reference length")
    if raw["kind"]=="claim":
        uuid.UUID(raw["player_uuid"]);uuid.UUID(raw["objective_id"])
        if type(raw.get("amount")) is not int or raw["amount"] not in (3000,15000,50000):raise ValueError("amount")
        if raw.get("disposition") not in ("PAID_PROVEN","NOT_APPLIED_PROVEN"):raise ValueError("claim disposition")
        key="bounty:v1:"+raw["objective_id"]+":"+raw["player_uuid"]
    else:
        uuid.UUID(raw["occurrence_uuid"])
        if raw.get("disposition")!="CLOSED_NO_PROGRESS":raise ValueError("source disposition")
        key=raw["server_uuid"]+":"+raw["occurrence_uuid"]
    digest=hashlib.sha256(json.dumps(raw,sort_keys=True,separators=(",",":")).encode()).hexdigest()
    return key,digest,stamp.replace(tzinfo=None)

def apply(raw,key,digest,stamp,args):
    import pymysql
    schema=os.environ["DOMBOUNTY_DB_SCHEMA"]
    if schema!=args.reviewed_schema or schema.lower() in {"mysql","sys","information_schema","performance_schema"}:raise ValueError("dedicated schema mismatch")
    connection=pymysql.connect(host=os.environ["DOMBOUNTY_DB_HOST"],port=int(os.environ.get("DOMBOUNTY_DB_PORT","3306")),user=os.environ["DOMBOUNTY_DB_USER"],password=os.environ["DOMBOUNTY_DB_PASSWORD"],database=schema,autocommit=False,connect_timeout=2,read_timeout=3,write_timeout=3,charset="utf8mb4")
    try:
        with connection.cursor() as c:
            c.execute("SET SESSION time_zone='+00:00'")
            c.execute("SET SESSION innodb_lock_wait_timeout=2")
            if raw["kind"]=="claim":
                c.execute("SELECT claim_key,amount,attempt_server,status FROM bounty_claim WHERE player_uuid=%s AND objective_id=%s FOR UPDATE",(raw["player_uuid"],raw["objective_id"]))
                current=c.fetchone()
                if not current or current[:3]!=(key,raw["amount"],raw["server_uuid"]):raise ValueError("immutable claim mismatch; do not recreate a lost ledger")
            else:
                c.execute("SELECT status FROM bounty_source_receipt WHERE server_uuid=%s AND occurrence_uuid=%s FOR UPDATE",(raw["server_uuid"],raw["occurrence_uuid"]))
                current=c.fetchone()
                if not current:raise ValueError("missing receipt; no reconstruction")
            c.execute("SELECT receipt_hash FROM bounty_reconciliation WHERE receipt_hash=%s FOR UPDATE",(digest,))
            if c.fetchone():connection.commit();return {"receipt_hash":digest,"duplicate":True,"paid_by_tool":False}
            status=current[3] if raw["kind"]=="claim" else current[0]
            if status not in ("UNKNOWN","PAYING","RESERVED","CONFLICT"):raise ValueError("case is already closed or immutable")
            if raw["kind"]=="claim":
                target="PAID" if raw["disposition"]=="PAID_PROVEN" else "HELD_NOT_APPLIED"
                c.execute("UPDATE bounty_claim SET status=%s,paid_at=IF(%s,%s,NULL),detail='operator-proof-no-replay' WHERE player_uuid=%s AND objective_id=%s",(target,target=="PAID",stamp,raw["player_uuid"],raw["objective_id"]))
            else:
                c.execute("UPDATE bounty_source_receipt SET status='CLOSED' WHERE server_uuid=%s AND occurrence_uuid=%s",(raw["server_uuid"],raw["occurrence_uuid"]))
            c.execute("INSERT INTO bounty_reconciliation(receipt_hash,case_key,disposition,actor,evidence_sha256,provider_reference,recorded_at,applied_at) VALUES(%s,%s,%s,%s,%s,%s,%s,CURRENT_TIMESTAMP(3))",(digest,key,raw["disposition"],raw["actor"],raw["evidence_sha256"],raw.get("provider_reference"),stamp))
            connection.commit()
            return {"receipt_hash":digest,"duplicate":False,"paid_by_tool":False}
    except BaseException:
        connection.rollback();raise
    finally:connection.close()

def main():
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument("receipt");parser.add_argument("--apply",action="store_true");parser.add_argument("--all-instances-quiesced",action="store_true");parser.add_argument("--reviewed-schema");args=parser.parse_args()
    try:
        with open(args.receipt,encoding="utf-8") as f:raw=json.load(f)
        key,digest,stamp=validate(raw)
        if args.apply:
            if not args.all_instances_quiesced or not args.reviewed_schema:raise ValueError("quiescence/schema review required")
            result=apply(raw,key,digest,stamp,args)
        else:result={"valid":True,"applied":False,"receipt_hash":digest,"paid_by_tool":False}
        print(json.dumps(result));return 0
    except Exception as error:
        print("Reconciliation failed: "+type(error).__name__+"; no payment/replay performed.",file=sys.stderr);return 1
if __name__=="__main__":raise SystemExit(main())
