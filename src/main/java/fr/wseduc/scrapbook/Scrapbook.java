package fr.wseduc.scrapbook;

import fr.wseduc.scrapbook.controllers.FolderControllerLegacy;
import fr.wseduc.scrapbook.controllers.FoldersControllerExplorer;
import fr.wseduc.scrapbook.controllers.FoldersControllerProxy;
import fr.wseduc.scrapbook.controllers.ScrapbookController;
import fr.wseduc.scrapbook.explorer.ScrapbookExplorerPlugin;
import fr.wseduc.scrapbook.explorer.PagesExplorerPlugin;
import fr.wseduc.scrapbook.services.ExportService;
import fr.wseduc.scrapbook.services.ScrapbookMetricsRecorderFactory;
import fr.wseduc.scrapbook.services.ScrapbookService;
import fr.wseduc.scrapbook.services.impl.ExportServiceImpl;
import fr.wseduc.scrapbook.services.impl.ScrapbookRepositoryEvents;
import fr.wseduc.scrapbook.services.impl.ScrapbookServiceMongoImpl;
import org.entcore.common.explorer.IExplorerPluginClient;
import org.entcore.common.explorer.impl.ExplorerRepositoryEvents;
import io.vertx.core.Promise;
import org.entcore.common.http.BaseServer;
import org.entcore.common.http.filter.ShareAndOwner;
import org.entcore.common.mongodb.MongoDbConf;
import org.entcore.common.notification.TimelineHelper;
import org.entcore.common.resources.ResourceBrokerRepositoryEvents;
import org.entcore.common.storage.StorageFactory;
import org.entcore.broker.api.utils.AddressParameter;
import org.entcore.broker.api.utils.BrokerProxyUtils;
import fr.wseduc.scrapbook.listeners.ResourceBrokerListenerImpl;
import org.entcore.common.share.ShareService;
import org.entcore.common.share.impl.ShareBrokerListenerImpl;
import org.entcore.common.user.RepositoryEvents;

import java.util.HashMap;
import java.util.Map;

public class Scrapbook extends BaseServer {


	public final static String APPLICATION = "scrapbook";
	public final static String SCRAPBOOK_TYPE = "scrapbook";
	public static final String PAGE_TYPE = "scrapbookPage";
	public final static String SCRAPBOOK_COLLECTION = "scrapbook";
	public final static String SCRAPBOOK_FOLDER_COLLECTION = "scrapbookFolder";
	public final static String SCRAPBOOK_PAGE_COLLECTION = "scrapbookPage";
	ScrapbookExplorerPlugin scrapbookPlugin;

	@Override
	public void start(Promise<Void> startPromise) throws Exception {
		super.start(startPromise);
    MongoDbConf.getInstance().setCollection("scrapbook");

    ScrapbookMetricsRecorderFactory.init(vertx, config());
		final TimelineHelper notification = new TimelineHelper(vertx, vertx.eventBus(), config);

		final ScrapbookRepositoryEvents scrapbookRepositoryEvents = new ScrapbookRepositoryEvents(vertx);

		final IExplorerPluginClient mainClient = IExplorerPluginClient.withBus(vertx, APPLICATION, SCRAPBOOK_TYPE);
		final Map<String, IExplorerPluginClient> pluginClientPerCollection = new HashMap<>();
		pluginClientPerCollection.put(SCRAPBOOK_COLLECTION, mainClient);
		final RepositoryEvents explorerRepository = new ExplorerRepositoryEvents(scrapbookRepositoryEvents, pluginClientPerCollection, mainClient);
		final RepositoryEvents resourceRepository = new ResourceBrokerRepositoryEvents(explorerRepository, vertx, APPLICATION, SCRAPBOOK_TYPE);
		setRepositoryEvents(resourceRepository);


		scrapbookPlugin = ScrapbookExplorerPlugin.create(securedActions);
		final PagesExplorerPlugin pagesExplorerPlugin = scrapbookPlugin.pagesPlugin();
		final ScrapbookServiceMongoImpl scrapbookService = new ScrapbookServiceMongoImpl(this.config(), vertx, getPathPrefix(config()), notification, scrapbookPlugin, pagesExplorerPlugin);
		final ExportService exportService = new ExportServiceImpl(vertx, scrapbookRepositoryEvents);



		addController(new ScrapbookController(SCRAPBOOK_COLLECTION, scrapbookService, exportService, new StorageFactory(vertx, config).getStorage(), vertx));
		if(config().getBoolean("use-explorer-folder-api", true)){
			addController(new FoldersControllerProxy(new FoldersControllerExplorer(vertx, scrapbookPlugin)));
		}else{
			addController(new FoldersControllerProxy(new FolderControllerLegacy(SCRAPBOOK_FOLDER_COLLECTION)));
		}

		MongoDbConf.getInstance().setCollection(SCRAPBOOK_COLLECTION);
		setDefaultResourceFilter(new ShareAndOwner());

		scrapbookPlugin.start();
		// add broker listener for workspace resources
        BrokerProxyUtils.addBrokerProxy(new ResourceBrokerListenerImpl(), vertx, new AddressParameter("application", "scrapbook"));
        // add broker listener for share service
        final ShareService shareService = scrapbookPlugin.createShareService(ScrapbookService.getGroupedActions(securedActions.values()));
        BrokerProxyUtils.addBrokerProxy(new ShareBrokerListenerImpl(this.securedActions, shareService), vertx, new AddressParameter("application", "scrapbook"));
	}

	@Override
	public void stop() throws Exception {
		super.stop();
		if(scrapbookPlugin != null){
			scrapbookPlugin.stop();
		}
	}

}
