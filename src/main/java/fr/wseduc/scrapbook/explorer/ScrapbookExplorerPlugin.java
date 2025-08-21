package fr.wseduc.scrapbook.explorer;

import fr.wseduc.mongodb.MongoDb;
import fr.wseduc.scrapbook.Scrapbook;
import fr.wseduc.webutils.security.SecuredAction;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.mongo.MongoClient;
import org.entcore.broker.api.dto.resources.ResourcesDeletedDTO;
import org.entcore.broker.api.publisher.BrokerPublisherFactory;
import org.entcore.broker.api.utils.AddressParameter;
import org.entcore.broker.proxy.ResourceBrokerPublisher;
import org.entcore.common.explorer.ExplorerMessage;
import org.entcore.common.explorer.ExplorerPluginFactory;
import org.entcore.common.explorer.IExplorerPlugin;
import org.entcore.common.explorer.IExplorerPluginCommunication;
import org.entcore.common.explorer.impl.ExplorerPluginResourceMongo;
import org.entcore.common.explorer.impl.ExplorerSubResource;
import org.entcore.common.share.ShareModel;
import org.entcore.common.share.ShareService;
import org.entcore.common.user.UserInfos;

import java.util.*;

public class ScrapbookExplorerPlugin extends ExplorerPluginResourceMongo {
    public static final String APPLICATION = Scrapbook.APPLICATION;
    public static final String TYPE = Scrapbook.SCRAPBOOK_TYPE;
    private final MongoClient mongoClient;
    private final ScrapbookFolderExplorerPlugin folderPlugin;
    private final PagesExplorerPlugin pagesPlugin;
    private final Map<String, SecuredAction> securedActions;
    private ShareService shareService;
    private final ResourceBrokerPublisher resourcePublisher;

    public static ScrapbookExplorerPlugin create(Map<String, SecuredAction> securedActions) throws Exception {
        final IExplorerPlugin plugin = ExplorerPluginFactory.createMongoPlugin((params)->{
            return new ScrapbookExplorerPlugin(params.getCommunication(), params.getDb(), securedActions);
        });
        return (ScrapbookExplorerPlugin) plugin;
    }

    public ScrapbookExplorerPlugin(IExplorerPluginCommunication communication, MongoClient mongoClient, final Map<String, SecuredAction> securedActions) {
        super(communication, mongoClient);
        this.mongoClient = mongoClient;
        this.folderPlugin = new ScrapbookFolderExplorerPlugin(this);
        this.pagesPlugin = new PagesExplorerPlugin(this);
        this.securedActions = securedActions;
        // Initialize resource publisher for deletion notifications
        this.resourcePublisher = BrokerPublisherFactory.create(
                ResourceBrokerPublisher.class,
                communication.vertx(),
                new AddressParameter("application", Scrapbook.APPLICATION)
        );
    }
    public PagesExplorerPlugin pagesPlugin(){ return pagesPlugin; }

    public ScrapbookFolderExplorerPlugin folderPlugin(){ return folderPlugin; }

    public MongoClient getMongoClient() {return mongoClient;}

    @Override
    protected String getCollectionName() {
        return Scrapbook.SCRAPBOOK_COLLECTION;
    }

    @Override
    protected Map<String, SecuredAction> getSecuredActions() {
        return securedActions;
    }

    public ShareService createShareService(final Map<String, List<String>> groupedActions) {
        this.shareService = createMongoShareService(Scrapbook.SCRAPBOOK_COLLECTION, securedActions, groupedActions);
        return this.shareService;
    }

    @Override
    protected Optional<ShareService> getShareService() {
        return Optional.ofNullable(shareService);
    }

    @Override
    protected String getApplication() {
        return APPLICATION;
    }

    @Override
    protected String getResourceType() {
        return TYPE;
    }

    @Override
    protected Future<ExplorerMessage> doToMessage(ExplorerMessage explorerMessage, JsonObject source) {
        final String id = source.getString("_id");
        final Optional<String> creatorId = getCreatorForModel(source).map(UserInfos::getUserId);
        explorerMessage.withName(source.getString("title", ""));
        explorerMessage.withDescription(source.getString("subTitle", ""));
        explorerMessage.withThumbnail(source.getString("icon"));
        explorerMessage.withTrashed(source.getInteger("trashed", 0) == 1);
        // "shared" only has meaning if it was explicitly set, otherwise it will reset the resources' shares
        if(source.containsKey("shared")) {
            final ShareModel shareModel = new ShareModel(source.getJsonArray("shared", new JsonArray()), securedActions, creatorId);
            explorerMessage.withShared(shareModel);
        }
        // set updated date
        final Object modified = source.getValue("modified");
        if(modified instanceof JsonObject){
            explorerMessage.withUpdatedAt(MongoDb.parseIsoDate((JsonObject) modified));
        }
        return Future.succeededFuture(explorerMessage);
    }

    @Override
    protected String getCreatedAtColumn() {
        return "created";
    }

    @Override
    public Optional<UserInfos> getCreatorForModel(final JsonObject json) {
        if(!json.containsKey("owner") || !json.getJsonObject("owner").containsKey("userId")){
            return Optional.empty();
        }
        final JsonObject owner = json.getJsonObject("owner");
        final UserInfos user = new UserInfos();
        user.setUserId( owner.getString("userId"));
        user.setUsername(owner.getString("displayName"));
        user.setLogin(owner.getString("login"));
        return Optional.ofNullable(user);
    }

    @Override
    protected void setCreatorForModel(UserInfos user, JsonObject json) {
        final JsonObject owner = new JsonObject();
        owner.put("userId", user.getUserId());
        owner.put("displayName", user.getUsername());
        owner.put("login", user.getLogin());
        json.put("owner", owner);
    }

    @Override
    protected List<ExplorerSubResource> getSubResourcesPlugin() {
        return Collections.singletonList(pagesPlugin);
    }

    @Override
    protected Future<List<Boolean>> doDelete(UserInfos user, List<String> ids) {
        return super.doDelete(user, ids).onSuccess(result -> {
            // Notify resource deletion via broker and dont wait for completion
            final ResourcesDeletedDTO notification = new ResourcesDeletedDTO(ids, Scrapbook.SCRAPBOOK_TYPE);
            resourcePublisher.notifyResourcesDeleted(notification);
        });
    }
}
