package fr.wseduc.scrapbook.listeners;

import io.vertx.core.json.JsonObject;
import org.entcore.broker.api.dto.resources.ResourceInfoDTO;
import org.entcore.broker.proxy.ResourceBrokerListener;
import org.entcore.common.resources.MongoResourceBrokerListenerImpl;

import java.util.Date;

/**
 * Implementation of ResourceBrokerListener for the Scrapbook module.
 * Retrieves resource information from the scrapbook collection.
 * Implements ResourceBrokerListener to detect Broker annotations.
 */
public class ResourceBrokerListenerImpl extends MongoResourceBrokerListenerImpl implements ResourceBrokerListener {

    /**
     * Name of the MongoDB collection containing scrapbook data
     */
    private static final String SCRAPBOOK_COLLECTION = "scrapbook";

    /**
     * Create a new MongoDB implementation of ResourceBrokerListener for scrapbooks.
     */
    public ResourceBrokerListenerImpl() {
        super(SCRAPBOOK_COLLECTION);
    }
    
    /**
     * Convert MongoDB scrapbook document to ResourceInfoDTO.
     * Overrides parent method to match the specific document structure in scrapbook.
     *
     * @param resource The MongoDB document from scrapbook collection
     * @return ResourceInfoDTO with extracted information
     */
    @Override
    protected ResourceInfoDTO convertToResourceInfoDTO(JsonObject resource) {
        if (resource == null) {
            return null;
        }
        
        try {
            // Extract basic information
            final String id = resource.getString("_id");
            final String title = resource.getString("title", "");
            
            // Use subTitle as description if no description field exists
            final String description = resource.getString("description", 
                resource.getString("subTitle", ""));
            
            // Use icon field as thumbnail
            final String thumbnail = resource.getString("icon", "");
            
            // Extract owner information from scrapbook-specific structure
            final JsonObject owner = resource.getJsonObject("owner", new JsonObject());
            final String authorId = owner.getString("userId", "");
            final String authorName = owner.getString("displayName", "");
            
            // Handle creation and modification dates
            Date creationDate = this.parseDate(resource.getValue("created"));
            // Use modified if exists, otherwise fall back to created date
            Date modificationDate = this.parseDate(
                resource.containsKey("modified") ? resource.getValue("modified") : resource.getValue("created", System.currentTimeMillis())
            );
            
            return new ResourceInfoDTO(
                id,
                title,
                description,
                thumbnail,
                authorName,
                authorId,
                creationDate,
                modificationDate
            );
        } catch (Exception e) {
            log.error("Error converting Scrapbook document to ResourceInfoDTO", e);
            return null;
        }
    }
}