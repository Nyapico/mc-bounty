package net.domcraft.bounty;

import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

final class DropListener implements Listener {
    private final DomBounty plugin;private final NamespacedKey occurrence,producer;
    DropListener(DomBounty plugin){this.plugin=plugin;occurrence=new NamespacedKey(plugin,"occurrence");producer=new NamespacedKey(plugin,"producer");}
    void watch(UUID id,UUID owner,Item item){item.getPersistentDataContainer().set(occurrence,PersistentDataType.STRING,id.toString());item.getPersistentDataContainer().set(producer,PersistentDataType.STRING,owner.toString());}
    private static int count(Player p,ItemStack sample){int total=0;for(ItemStack item:p.getInventory().getStorageContents())if(item!=null && item.isSimilar(sample))total+=item.getAmount();return total;}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void onMerge(ItemMergeEvent event){
        if(event.getEntity().getPersistentDataContainer().has(occurrence,PersistentDataType.STRING) || event.getTarget().getPersistentDataContainer().has(occurrence,PersistentDataType.STRING))event.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void onPickup(EntityPickupItemEvent event){
        var item=event.getItem();var pdc=item.getPersistentDataContainer();String id=pdc.get(occurrence,PersistentDataType.STRING),owner=pdc.get(producer,PersistentDataType.STRING);
        if(id==null || owner==null)return;
        if(!(event.getEntity() instanceof Player player) || !player.getUniqueId().toString().equals(owner)){
            // A transferred/purchased item cannot later become its producer's fresh achievement.
            pdc.remove(occurrence);pdc.remove(producer);return;
        }
        var stack=item.getItemStack().clone();int quantity=stack.getAmount();
        if(quantity!=1 || event.getRemaining()!=0)return;
        int before=count(player,stack);long acquiredAtMillis=System.currentTimeMillis();
        Bukkit.getScheduler().runTask(plugin,()->{
            if(event.isCancelled() || !player.isOnline() || (item.isValid() && item.getItemStack().getAmount()>=quantity) || count(player,stack)<before+quantity)return;
            pdc.remove(occurrence);pdc.remove(producer);
            try{plugin.confirmSuccess(UUID.fromString(id),acquiredAtMillis);}catch(IllegalArgumentException ignored){}
        });
    }
}
