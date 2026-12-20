import org.l2jmobius.commons.network.Connection;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.network.ConnectionState;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.serverpackets.ServerPacket;

/** Disposable fixture only: no socket and no packet bytes, but a reciprocal in-game owner binding. */
final class InertActor {
  static GameClient bind(Player actor) {
    final Connection<GameClient> connection=new Connection<>(null,null,null,null) {
      @Override public boolean isOpen(){ return true; }
      @Override public String getRemoteAddress(){ return "127.0.0.1"; }
      @Override public void close(){ }
    };
    final GameClient client=new GameClient(connection) {
      @Override public void sendPacket(ServerPacket packet){ if(packet!=null) packet.runImpl(getPlayer()); }
      @Override public void closeNow(){ }
    };
    connection.setClient(client);
    client.setAccountName(actor.getAccountName());
    client.setPlayer(actor);
    client.setConnectionState(ConnectionState.IN_GAME);
    actor.setClient(client);
    actor.setOnlineStatus(true,false);
    actor.spawnMe(actor.getX(),actor.getY(),actor.getZ());
    return client;
  }
}
