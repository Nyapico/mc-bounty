package net.domcraft.bounty;

import java.sql.*;
import java.time.*;
import java.util.*;

/** All state is shared InnoDB state. Never falls back to a local balance/progress store. */
public final class BountyRepository {
    private final String url,user,password; private final int connectMs,socketMs; private final UUID server;
    private static final Calendar UTC = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
    public record Claim(UUID player,UUID objective,long amount,String key) {}
    public record View(Catalog.Objective objective,Map<String,Integer> progress,String claim) {
        public boolean complete(){return objective.biomes().stream().allMatch(b->progress.getOrDefault(b,0)>=objective.target());}
    }
    public BountyRepository(String url,String user,String password,int connectMs,int socketMs,UUID server) {
        if(url==null || !url.startsWith("jdbc:mysql:") || user==null || password==null) throw new IllegalArgumentException("Missing dedicated MySQL environment");
        try{Class.forName("com.mysql.cj.jdbc.Driver",true,BountyRepository.class.getClassLoader());}catch(ClassNotFoundException e){throw new IllegalArgumentException("Dedicated MySQL driver unavailable",e);}
        this.url=url;this.user=user;this.password=password;this.connectMs=connectMs;this.socketMs=socketMs;this.server=server;
    }
    public Connection open() throws SQLException {
        Properties props=new Properties();props.setProperty("user",user);props.setProperty("password",password);
        props.setProperty("connectTimeout",Integer.toString(connectMs));props.setProperty("socketTimeout",Integer.toString(socketMs));
        props.setProperty("connectionTimeZone","UTC");props.setProperty("forceConnectionTimeZoneToSession","true");
        Connection c=DriverManager.getConnection(url,props);
        try(Statement s=c.createStatement()){s.execute("SET SESSION time_zone = '+00:00'");s.execute("SET SESSION innodb_lock_wait_timeout = 2");}
        catch(SQLException e){c.close();throw e;}
        return c;
    }
    private static PreparedStatement prepare(Connection c,String sql,Object...args) throws SQLException {
        var s=c.prepareStatement(sql);s.setQueryTimeout(3);
        for(int i=0;i<args.length;i++){
            Object v=args[i];if(v instanceof UUID) v=v.toString();
            if(v instanceof Instant t) s.setTimestamp(i+1,Timestamp.from(t),(Calendar)UTC.clone());else s.setObject(i+1,v);
        }return s;
    }
    private static int update(Connection c,String sql,Object...args)throws SQLException {try(var s=prepare(c,sql,args)){return s.executeUpdate();}}
    private static Instant instant(ResultSet r,String name)throws SQLException {return r.getTimestamp(name,(Calendar)UTC.clone()).toInstant();}
    private static Instant now(Connection c)throws SQLException {
        long before=System.currentTimeMillis();
        try(var s=prepare(c,"SELECT CURRENT_TIMESTAMP(3) AS n");var r=s.executeQuery()){
            r.next();Instant time=instant(r,"n");long after=System.currentTimeMillis();
            if(after<before || after-before>100 || Math.abs(time.toEpochMilli()-(before+(after-before)/2))>50)
                throw new SQLException("DB/host UTC clock probe gate failed","08006");
            return time;
        }
    }
    public void initialize(String schema,boolean create)throws SQLException {
        try(var c=open()){
            now(c); // No schema/startup transitions if UTC clock/RTT health cannot be verified.
            if(create) for(String sql:schema.replaceAll("(?m)^--.*$","").split(";")) if(!sql.isBlank()) try(var s=c.createStatement()){s.execute(sql);}
            c.setAutoCommit(false);
            try {
                update(c,"UPDATE bounty_source_receipt SET status='UNKNOWN' WHERE server_uuid=? AND status='RESERVED'",server);
                update(c,"UPDATE bounty_claim SET status='UNKNOWN',detail='restart-during-payment' WHERE attempt_server=? AND status='PAYING'",server);
                c.commit();
            }catch(SQLException e){c.rollback();throw e;}
        }
    }
    public boolean reserve(Success fact)throws SQLException {
        if(!Catalog.accepts(fact)) return false;
        try(var c=open()){
            c.setAutoCommit(false);
            try{
                Instant now=now(c);
                if(fact.occurred().isAfter(now.plusSeconds(5)) || fact.occurred().isBefore(now.minusSeconds(30))) {c.rollback();return false;}
                long epoch;
                try(var s=prepare(c,"SELECT reset_epoch,enabled,not_before,server_uuid FROM bounty_world_epoch WHERE world_uuid=? FOR UPDATE",fact.world());var r=s.executeQuery()){
                    if(!r.next() || !r.getBoolean("enabled") || now.isBefore(instant(r,"not_before")) || !r.getString("server_uuid").equals(server.toString())) {c.rollback();return false;}
                    epoch=r.getLong("reset_epoch");
                }
                try(var s=prepare(c,"SELECT payload_hash,status FROM bounty_source_receipt WHERE server_uuid=? AND occurrence_uuid=? FOR UPDATE",server,fact.occurrence());var r=s.executeQuery()){
                    if(r.next()) {
                        boolean mismatch=!r.getString("payload_hash").equals(fact.hash());
                        if(mismatch) update(c,"UPDATE bounty_source_receipt SET status='CONFLICT' WHERE server_uuid=? AND occurrence_uuid=?",server,fact.occurrence());
                        c.commit();return false;
                    }
                }
                String natural=fact.kind().equals("GEM")?Success.digest(fact.world()+"|"+epoch+"|"+fact.x()+"|"+fact.y()+"|"+fact.z()):null;
                int inserted=update(c,"INSERT IGNORE INTO bounty_source_receipt(server_uuid,occurrence_uuid,payload_hash,player_uuid,kind,item_id,quantity,world_uuid,reset_epoch,biome,x,y,z,occurred_at,received_at,status,natural_key) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'RESERVED',?)",
                    server,fact.occurrence(),fact.hash(),fact.player(),fact.kind(),fact.item(),fact.quantity(),fact.world(),epoch,fact.biome(),fact.x(),fact.y(),fact.z(),fact.occurred(),now,natural);
                c.commit();return inserted==1;
            }catch(SQLException e){c.rollback();throw e;}
        }
    }
    public boolean confirm(UUID occurrence,Instant acquired)throws SQLException {
        try(var c=open()){
            c.setAutoCommit(false);
            try{
                // World gate is locked before receipt in every write transaction.
                UUID world;
                try(var s=prepare(c,"SELECT world_uuid FROM bounty_source_receipt WHERE server_uuid=? AND occurrence_uuid=?",server,occurrence);var r=s.executeQuery()){
                    if(!r.next()){c.rollback();return false;}world=UUID.fromString(r.getString(1));
                }
                long epoch;Instant notBefore;
                try(var s=prepare(c,"SELECT reset_epoch,enabled,not_before FROM bounty_world_epoch WHERE world_uuid=? FOR UPDATE",world);var r=s.executeQuery()){
                    if(!r.next() || !r.getBoolean("enabled")){c.rollback();return false;}
                    epoch=r.getLong("reset_epoch");notBefore=instant(r,"not_before");
                }
                UUID player;String kind,biome;int quantity;Instant occurred,received;
                try(var s=prepare(c,"SELECT * FROM bounty_source_receipt WHERE server_uuid=? AND occurrence_uuid=? FOR UPDATE",server,occurrence);var r=s.executeQuery()){
                    if(!r.next() || !r.getString("status").equals("RESERVED") || r.getLong("reset_epoch")!=epoch){c.rollback();return false;}
                    player=UUID.fromString(r.getString("player_uuid"));kind=r.getString("kind");biome=r.getString("biome");quantity=r.getInt("quantity");occurred=instant(r,"occurred_at");received=instant(r,"received_at");
                }
                Instant time=now(c);
                if(time.isBefore(notBefore) || received.isBefore(notBefore) || acquired.isBefore(received)
                    || acquired.isBefore(occurred) || acquired.isAfter(time.plusSeconds(5)) || acquired.isBefore(time.minusSeconds(15))) {
                    update(c,"UPDATE bounty_source_receipt SET status='UNKNOWN' WHERE server_uuid=? AND occurrence_uuid=?",server,occurrence);
                    c.commit();return false;
                }
                for(var type:PeriodResolver.Type.values()) {
                    var objective=ensure(c,PeriodResolver.current(type,acquired));
                    if(objective.window().start().isBefore(notBefore) || !objective.kind().equals(kind) || !objective.biomes().contains(biome) || !objective.window().contains(occurred) || !objective.window().contains(received))continue;
                    update(c,"INSERT INTO bounty_progress(player_uuid,objective_id,biome,count) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE count=LEAST(?,count+?)",player,objective.window().id(),biome,Math.min(objective.target(),quantity),objective.target(),quantity);
                }
                update(c,"UPDATE bounty_source_receipt SET status='CONFIRMED',confirmed_at=?,acquired_at=? WHERE server_uuid=? AND occurrence_uuid=?",time,acquired,server,occurrence);
                c.commit();return true;
            }catch(SQLException e){c.rollback();throw e;}
        }
    }
    private static Catalog.Objective ensure(Connection c,PeriodResolver.Window w)throws SQLException {
        var o=Catalog.choose(w);
        update(c,"INSERT IGNORE INTO bounty_period(id,period_type,start_utc,end_utc,kind,biomes,target,reward,catalog_hash) VALUES(?,?,?,?,?,?,?,?,?)",w.id(),w.type().name(),w.start(),w.end(),o.kind(),String.join(",",o.biomes()),o.target(),o.reward(),Catalog.REVISION);
        try(var s=prepare(c,"SELECT * FROM bounty_period WHERE period_type=? AND start_utc=? FOR UPDATE",w.type().name(),w.start());var r=s.executeQuery()) {if(!r.next())throw new SQLException("Period unavailable");return objective(r);}
    }
    private static Catalog.Objective objective(ResultSet r)throws SQLException {
        var w=new PeriodResolver.Window(PeriodResolver.Type.valueOf(r.getString("period_type")),instant(r,"start_utc"),instant(r,"end_utc"));
        return new Catalog.Objective(w,r.getString("kind"),List.of(r.getString("biomes").split(",")),r.getInt("target"),r.getLong("reward"));
    }
    private static Map<String,Integer> progress(Connection c,UUID player,UUID id)throws SQLException {
        Map<String,Integer> counts=new HashMap<>();
        try(var s=prepare(c,"SELECT biome,count FROM bounty_progress WHERE player_uuid=? AND objective_id=?",player,id);var r=s.executeQuery()){while(r.next())counts.put(r.getString(1),r.getInt(2));}return Map.copyOf(counts);
    }
    public List<View> views(UUID player)throws SQLException {
        try(var c=open()){
            c.setAutoCommit(false);
            try{
                Instant time=now(c);
                for(var t:PeriodResolver.Type.values())ensure(c,PeriodResolver.current(t,time));
                var result=new ArrayList<View>();
                try(var s=prepare(c,"SELECT * FROM bounty_period p WHERE start_utc<=? AND (end_utc>? OR EXISTS (SELECT 1 FROM bounty_claim c WHERE c.objective_id=p.id AND c.player_uuid=? AND c.status IN ('UNKNOWN','PAYING','HELD_NOT_APPLIED'))) ORDER BY start_utc DESC,period_type",time,time.minus(Duration.ofHours(24)),player);var r=s.executeQuery()){
                    while(r.next()){
                        var o=objective(r);String state="READY";
                        try(var q=prepare(c,"SELECT status FROM bounty_claim WHERE player_uuid=? AND objective_id=?",player,o.window().id());var cr=q.executeQuery()){if(cr.next())state=cr.getString(1);}
                        var view=new View(o,progress(c,player,o.window().id()),state);
                        if(o.window().contains(time) || view.complete() || !state.equals("READY"))result.add(view);
                    }
                }c.commit();return List.copyOf(result);
            }catch(SQLException e){c.rollback();throw e;}
        }
    }
    public Claim beginClaim(UUID player,UUID id,String provider)throws SQLException {
        try(var c=open()){
            c.setAutoCommit(false);
            try {
                Catalog.Objective o;
                try(var s=prepare(c,"SELECT * FROM bounty_period WHERE id=? FOR UPDATE",id);var r=s.executeQuery()) {if(!r.next()){c.rollback();return null;}o=objective(r);}
                Instant time=now(c); // Evaluate deadline only after the potentially waiting period lock.
                if(!o.window().claimable(time) || time.isBefore(o.window().start())){c.rollback();return null;}
                var counts=progress(c,player,id);
                if(o.biomes().stream().anyMatch(b->counts.getOrDefault(b,0)<o.target())){c.rollback();return null;}
                String key="bounty:v1:"+id+":"+player;
                int n=update(c,"INSERT IGNORE INTO bounty_claim(player_uuid,objective_id,claim_key,amount,attempt_server,provider,status,started_at) VALUES(?,?,?,?,?,?,'PAYING',?)",player,id,key,o.reward(),server,provider,time);
                c.commit();return n==1?new Claim(player,id,o.reward(),key):null;
            }catch(SQLException e){c.rollback();throw e;}
        }
    }
    /** Only a definitely unattempted or rejected Vault credit can release the unique claim. */
    public void releaseClaim(Claim claim)throws SQLException {
        try(var c=open()){
            update(c,"DELETE FROM bounty_claim WHERE player_uuid=? AND objective_id=? AND claim_key=? AND amount=? AND attempt_server=? AND status='PAYING'",
                claim.player(),claim.objective(),claim.key(),claim.amount(),server);
        }
    }
    public void finishClaim(Claim claim,boolean paid,String provider,String detail)throws SQLException {
        try(var c=open()){
            update(c,"UPDATE bounty_claim SET status=?,paid_at=IF(?,CURRENT_TIMESTAMP(3),NULL),provider=?,detail=? WHERE player_uuid=? AND objective_id=? AND claim_key=? AND status='PAYING' AND attempt_server=?",
                    paid?"PAID":"UNKNOWN",paid,provider,detail,claim.player(),claim.objective(),claim.key(),server);
        }
    }
}
