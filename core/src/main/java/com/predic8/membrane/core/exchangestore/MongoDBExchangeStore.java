/* Copyright 2025 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.exchangestore;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.ReplaceOptions;
import com.predic8.membrane.annot.MCAttribute;
import com.predic8.membrane.annot.MCElement;
import com.predic8.membrane.core.exchange.AbstractExchange;
import com.predic8.membrane.core.exchange.snapshots.AbstractExchangeSnapshot;
import com.predic8.membrane.core.proxies.Proxy;
import com.predic8.membrane.core.proxies.RuleKey;
import com.predic8.membrane.core.router.*;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;


@MCElement(name = "mongoDBExchangeStore")
public class MongoDBExchangeStore extends AbstractPersistentExchangeStore {
    private static final Logger log = LoggerFactory.getLogger(MongoDBExchangeStore.class);

    private String connection;
    private String database;
    private String collectionName;
    private MongoClient client;
    private MongoCollection<Document> collection;
    private static final ObjectMapper objectMapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    // Needed for the configuration, which instantiates the store by reflection.
    public MongoDBExchangeStore() {
    }

    MongoDBExchangeStore(MongoCollection<Document> collection) {
        this.collection = collection;
    }

    @Override
    public void init(Router router) {
        super.init(router);
        if (client == null) {
            client = MongoClients.create(connection);
        }
        if (collection == null) {
            collection = client.getDatabase(database).getCollection(collectionName);
        }
    }

    @Override
    protected void writeToStore(List<AbstractExchangeSnapshot> exchanges) {
        List<Document> documents = new ArrayList<>();
        for (AbstractExchangeSnapshot exchange : exchanges) {
            try {
                Document doc = exchangeDoc(exchange);
                if (doc != null) documents.add(doc);
            } catch (Exception e) {
                log.error("Error converting exchange to MongoDB document", e);
            }
        }
        for (Document doc : documents) {
            collection.replaceOne(new Document("id", doc.get("id")), doc, new ReplaceOptions().upsert(true));
        }
    }

    private Document exchangeDoc(AbstractExchangeSnapshot exchange) {
        try {
            return Document.parse(objectMapper.writeValueAsString(exchange));
        } catch (JsonProcessingException e) {
            log.error("Error converting exchange to JSON", e);
            return null;
        }
    }

    @Override
    public void remove(AbstractExchange exchange) {
        collection.deleteOne(eq("id", exchange.getId()));
    }

    @Override
    public void removeAllExchanges(Proxy proxy) {
        // Matches the "rule" field that FakeProxy writes into every stored exchange.
        collection.deleteMany(new Document("rule.name", proxy.getName())
                .append("rule.port", proxy.getKey().getPort()));
    }

    @Override
    public void removeAllExchanges(AbstractExchange[] exchanges) {
        collection.deleteMany(in("id", Arrays.stream(exchanges)
                .mapToLong(AbstractExchange::getId)
                .boxed()
                .toList()));
    }

    @Override
    public AbstractExchange[] getExchanges(RuleKey ruleKey) {
        List<AbstractExchange> res = new ArrayList<>();
        for (Document doc : collection.find()) {
            res.add(convertMongoJSONToAbstractExchange(doc).toAbstractExchange());
        }
        return res.toArray(AbstractExchange[]::new);
    }

    @Override
    public List<AbstractExchange> getAllExchangesAsList() {
        List<AbstractExchange> res = new ArrayList<>();
        for (Document doc : collection.find()) {
            res.add(convertMongoJSONToAbstractExchange(doc).toAbstractExchange());
        }
        return res;
    }

    private static AbstractExchangeSnapshot convertMongoJSONToAbstractExchange(Document doc) {
        try {
            Document copy = new Document(doc);
            copy.remove("_id");
            return objectMapper.convertValue(copy, AbstractExchangeSnapshot.class);
        } catch (IllegalArgumentException e) {
            log.error("Error converting MongoDB document to AbstractExchangeSnapshot", e);
            throw new RuntimeException(e);
        }
    }

    @Override
    public void collect(ExchangeCollector collector) {
        for (Document doc : collection.find().into(new ArrayList<>())) {
            collector.collect(convertMongoJSONToAbstractExchange(doc).toAbstractExchange());
        }
    }


    @Override
    public AbstractExchange getExchangeById(long id) {
        return getFromStoreById(id).toAbstractExchange();
    }

    @Override
    public AbstractExchangeSnapshot getFromStoreById(long id) {
        return convertMongoJSONToAbstractExchange(Objects.requireNonNull(collection.find(eq("id", id)).first()));
    }


    @MCAttribute
    public void setConnection(String connection) {
        this.connection = connection;
    }

    @MCAttribute
    public void setDatabase(String database) {
        this.database = database;
    }

    @MCAttribute
    public void setCollection(String collectionName) {
        this.collectionName = collectionName;
    }

    public String getConnection() {
        return connection;
    }

    public String getDatabase() {
        return database;
    }

    public String getCollection() {
        return collectionName;
    }
}
