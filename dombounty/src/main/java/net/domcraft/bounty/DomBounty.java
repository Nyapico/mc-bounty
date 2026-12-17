package net.domcraft.bounty;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class DomBounty extends JavaPlugin implements CommandExecutor {
    private final ExecutorService worker=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(64),r->{Thread t=new Thread(r,"DomBounty-db");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    private final SourceCircuit sourceCircuit=new SourceCircuit();
    private volatile boolean ready;private BountyRepository repository;private UUID server;private DropListener drops;
    private volatile boolean closing;

    @Override public void onEnable() {
        saveDefaultConfig();Objects.requireNonNull(getCommand("bounty")).setExecutor(this);
        drops=new DropListener(this);getServer().getPluginManager().registerEvents(drops,this);
        if(!getConfig().getBoolean("enabled") || !getConfig().getBoolean("catalog-verified")) {
            getLogger().info("disabled candidate; world/catalog verification required.");return;
        }
        try {
            server=UUID.fromString(getConfig().getString("server-uuid",""));
            if(server.equals(new UUID(0,0)))throw new IllegalArgumentException("Actual server UUID required");
            repository=new BountyRepository(env("database.url-env"),env("database.user-env"),env("database.password-env"),getConfig().getInt("database.connect-timeout-ms",1500),getConfig().getInt("database.socket-timeout-ms",2500),server);
            String schema;
            try(var in=Objects.requireNonNull(getResource("migrations/V001__bounty.sql"))){schema=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
            worker.execute(()->{
                try{repository.initialize(schema,getConfig().getBoolean("database.create-schema"));
                    ready=!closing;}
                catch(SQLException e){sqlError("startup",e);}
            });
        }catch(Exception e){getLogger().severe("DomBounty startup validation failed; disabled ("+e.getClass().getSimpleName()+").");}
    }
    private String env(String path){String key=getConfig().getString(path,"");return key.isEmpty()?null:System.getenv(key);}
    @Override public void onDisable(){closing=true;ready=false;worker.shutdown();}
    private void sqlError(String action,SQLException e) {
        // SQLException messages may contain URLs/credentials; log only the classification.
        sourceCircuit.recordFault();
        getLogger().warning("Bounty "+action+" unresolved: SQLState="+e.getSQLState()+", code="+e.getErrorCode()+". No automatic replay/payment.");
    }
    /** Synchronous main-thread, bounded JDBC reservation. False must not cancel ordinary source delivery. */
    public boolean reserveSuccess(UUID occurrenceId,UUID playerUUID,String sourceKind,String itemId,int quantity,
                                  UUID worldUUID,String biomeKey,int x,int y,int z,long occurredAtMillis) {
        if(!ready || !Bukkit.isPrimaryThread() || sourceCircuit.blocked())return false;
        var player=Bukkit.getPlayer(playerUUID);var world=Bukkit.getWorld(worldUUID);
        if(player==null || joinSyncLocked(player) || world==null || !player.getWorld().getUID().equals(worldUUID)
            || (player.getGameMode()!=org.bukkit.GameMode.SURVIVAL && player.getGameMode()!=org.bukkit.GameMode.ADVENTURE)
            || world.getEnvironment()!=org.bukkit.World.Environment.NORMAL
            || !getConfig().getStringList("allowed-world-uuids").contains(worldUUID.toString())
            || !world.isChunkLoaded(x>>4,z>>4))return false;
        var block=world.getBlockAt(x,y,z);
        if(!block.getBiome().getKey().toString().equals(biomeKey))return false;
        if("NORMAL_FISH".equals(sourceKind) && block.getType()!=org.bukkit.Material.WATER && block.getType()!=org.bukkit.Material.BUBBLE_COLUMN)return false;
        try{return repository.reserve(new Success(occurrenceId,playerUUID,sourceKind,itemId,quantity,server,worldUUID,biomeKey,x,y,z,Instant.ofEpochMilli(occurredAtMillis)));}
        catch(SQLException e){sqlError("reserve",e);return false;}
        catch(IllegalArgumentException e){getLogger().warning("Rejected malformed Bounty receipt.");return false;}
    }
    /** Only call after actual producer acquisition. RESERVED only; UNKNOWN is never auto-confirmed. */
    public boolean confirmSuccess(UUID occurrenceId) { return confirmSuccess(occurrenceId,System.currentTimeMillis()); }
    /** Trusted producer callback timestamp, fixed at the acquisition event and verified next tick. */
    public boolean confirmSuccess(UUID occurrenceId,long acquiredAtMillis) {
        if(!ready || !Bukkit.isPrimaryThread() || sourceCircuit.blocked())return false;
        try{return repository.confirm(occurrenceId,Instant.ofEpochMilli(acquiredAtMillis));}catch(SQLException e){sqlError("confirm",e);return false;}
    }
    /** Tags only the newly generated ground item; never scans/relabels existing items. */
    public void watchDrop(UUID occurrenceId,UUID producer,Item item) {
        if(ready && Bukkit.isPrimaryThread())drops.watch(occurrenceId,producer,item);
    }
    private void reply(UUID player,String message){if(closing)return;Bukkit.getScheduler().runTask(this,()->{Player p=Bukkit.getPlayer(player);if(p!=null)p.sendMessage(message);});}
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if(!(sender instanceof Player player)){sender.sendMessage("プレイヤー専用です。");return true;}
        if(!player.hasPermission("dombounty.use")){player.sendMessage("権限がありません。");return true;}
        if(!ready){player.sendMessage("探索バウンティは準備・確認中です。進捗と受領は現在停止しています。");return true;}
        UUID id=player.getUniqueId();
        if(args.length==0){
            try{worker.execute(()->{
                try{var views=repository.views(id);var text=new StringBuilder("§6共通探索バウンティ（JST毎日/月曜/1日05:00更新）");
                    Instant time=Instant.now();var format=DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(ZoneId.of("Asia/Tokyo"));
                    for(var view:views){var o=view.objective();boolean active=o.window().contains(time);
                        text.append("\n§e").append(switch(o.window().type()){case DAILY->"日次";case WEEKLY->"週次";case MONTHLY->"月次";}).append(active?"":" 達成済み前期間");
                        text.append(" §f").append(o.kind().equals("GEM")?"ペリドット":"通常魚7種合算");
                        for(String biome:o.biomes())text.append("\n  ").append(biome).append(" ").append(view.progress().getOrDefault(biome,0)).append("/").append(o.target());
                        text.append("\n  報酬 ").append(o.reward()).append("円 / ").append(view.complete()?state(view.claim()):"未達成");
                        text.append(" / 終了 ").append(format.format(o.window().end()));
                        text.append(" / 受領期限 ").append(format.format(o.window().end().plus(Duration.ofHours(24))));
                        if(active)text.append(" / 残り ").append(Math.max(0,Duration.between(time,o.window().end()).toMinutes())).append("分");
                        if(view.complete() && view.claim().equals("READY"))text.append("\n  /bounty claim ").append(o.window().id());
                    }
                    if(!getConfig().getBoolean("claims-enabled"))text.append("\n§7報酬受領は通貨・台帳検証待ちです。");
                    if(sourceCircuit.blocked())text.append("\n§cDB障害による加算停止区間です。保存前成果の遡及加算は行いません。");
                    text.append("\n§7未承認・更新中の世界では加算停止。本人が取得した正規成果だけ計上します。");reply(id,text.toString());
                }catch(SQLException e){sqlError("view",e);reply(id,"台帳を確認できません。進捗・受領は確認中です。");}
            });}catch(RejectedExecutionException e){player.sendMessage("確認が混雑しています。少し待ってください。");}return true;
        }
        if(args.length!=2 || !args[0].equalsIgnoreCase("claim")){player.sendMessage("/bounty または /bounty claim <課題UUID>");return true;}
        UUID objective;try{objective=UUID.fromString(args[1]);}catch(IllegalArgumentException e){player.sendMessage("課題UUIDを確認してください。");return true;}
        Economy economy=verifiedEconomy();
        if(economy==null){player.sendMessage("通貨受領は安全確認待ちです。自動再支給は行いません。");return true;}
        if(joinSyncLocked(player)){player.sendMessage("参加同期中です。同期完了後に受領してください。");return true;}
        final String requestedProvider=economy.getName();
        try{worker.execute(()->{
            try{
                var claim=repository.beginClaim(id,objective,requestedProvider);
                if(claim==null){reply(id,"未達成・期限切れ・受領済み、または支給確認中です。");return;}
                if(closing)return; // Durable PAYING becomes UNKNOWN on next startup; never retry.
                Bukkit.getScheduler().runTask(this,()->payOnce(claim,economy,player));
            }catch(SQLException e){sqlError("claim-reservation",e);reply(id,"受領の記録を確認できません。確認中として扱い、再支給しません。");}
        });}catch(RejectedExecutionException e){player.sendMessage("受領確認が混雑しています。少し待ってください。");}return true;
    }
    private Economy verifiedEconomy(){
        if(!getConfig().getBoolean("claims-enabled") || !getConfig().getBoolean("claims.vault-once-reviewed"))return null;
        if(Bukkit.getPluginManager().getPlugin("Vault")==null)return null;
        var registration=Bukkit.getServicesManager().getRegistration(Economy.class);
        if(registration==null)return null;var economy=registration.getProvider();
        return economy.isEnabled() && economy.getName().equals(getConfig().getString("claims.expected-provider",""))?economy:null;
    }
    /** MPB is optional; a present but unreadable bridge cannot authorize a payout. */
    private boolean joinSyncLocked(Player player){
        var mpb=Bukkit.getPluginManager().getPlugin("MySqlPlayerBridge");
        if(mpb==null)return false;
        if(!mpb.isEnabled())return true;
        try{
            Object handler=mpb.getClass().getField("mySqlConnectionHandler").get(null);
            Object manager=handler.getClass().getMethod("getMySqlDataManager").invoke(handler);
            return !Boolean.FALSE.equals(manager.getClass().getMethod("isJoinSyncLocked",UUID.class).invoke(manager,player.getUniqueId()));
        }catch(ReflectiveOperationException|RuntimeException e){return true;}
    }
    private boolean sameActor(Player actor,UUID player){return actor!=null&&actor.isOnline()&&Bukkit.getPlayer(player)==actor;}
    private void payOnce(BountyRepository.Claim claim,Economy economy,Player actor){
        if(closing||!ready||!Bukkit.isPrimaryThread()||!sameActor(actor,claim.player())||joinSyncLocked(actor)||verifiedEconomy()!=economy){
            finishPayment(claim,false,true,economy.getName(),"payout-not-started");return;
        }
        try{
            // The DB claim is already uniquely reserved. Invoke Vault exactly once on this tick.
            var result=economy.depositPlayer(actor,claim.amount());
            if(result==null){finishPayment(claim,false,false,economy.getName(),"vault-null-result");return;}
            boolean paid=result.transactionSuccess();
            finishPayment(claim,paid,!paid,economy.getName(),paid?"vault-success":"vault-failure");
        }catch(RuntimeException e){
            // An exception may follow a credit. Keep the unique claim blocked; never replay it.
            finishPayment(claim,false,false,economy.getName(),"vault-exception");
        }
    }
    private void finishPayment(BountyRepository.Claim claim,boolean paid,boolean notApplied,String provider,String detail){
        try{worker.execute(()->{
            try{
                if(notApplied)repository.releaseClaim(claim);else repository.finishClaim(claim,paid,provider,detail);
                reply(claim.player(),paid?"報酬を受領しました。":notApplied?"報酬は支給されていません。同期・通貨状態を確認して再度お試しください。":"支給結果を確認中です。再クリックしても再支給しません。");
            }catch(SQLException e){sqlError("payment-result",e);reply(claim.player(),"支給結果の記録が確認中です。管理者の照合まで再支給しません。");}
        });}catch(RejectedExecutionException e){getLogger().severe("Payment result persistence unavailable; durable PAYING must be reconciled, never replayed.");}
    }
    private static String state(String s){return switch(s){case "READY"->"受領可能";case "PAID"->"受領済み";case "PAYING"->"支給処理中";case "HELD_NOT_APPLIED"->"未支給確定・管理対応待ち";default->"支給確認中（再支給停止）";};}
}
