package com.searchcenter.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "search-center")
public class SearchCenterProperties {
    private String maintenanceLockName = "search_index_maintenance";
    private final Index index = new Index();
    private final Sync sync = new Sync();
    private final Reindex reindex = new Reindex();

    public String getMaintenanceLockName() {
        return maintenanceLockName;
    }

    public void setMaintenanceLockName(String maintenanceLockName) {
        this.maintenanceLockName = maintenanceLockName;
    }

    public Index getIndex() {
        return index;
    }

    public Sync getSync() {
        return sync;
    }

    public Reindex getReindex() {
        return reindex;
    }

    public static class Index {
        private String aliasName = "search_documents";
        private int shards = 1;
        private int replicas = 0;
        private int aggregationSize = 20;

        public String getAliasName() {
            return aliasName;
        }

        public void setAliasName(String aliasName) {
            this.aliasName = aliasName;
        }

        public int getShards() {
            return shards;
        }

        public void setShards(int shards) {
            this.shards = shards;
        }

        public int getReplicas() {
            return replicas;
        }

        public void setReplicas(int replicas) {
            this.replicas = replicas;
        }

        public int getAggregationSize() {
            return aggregationSize;
        }

        public void setAggregationSize(int aggregationSize) {
            this.aggregationSize = aggregationSize;
        }
    }

    public static class Sync {
        private boolean enabled = true;
        private long fixedDelayMs = 5000;
        private int batchSize = 500;
        private int overlapSeconds = 5;
        private int lockLeaseSeconds = 60;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getFixedDelayMs() {
            return fixedDelayMs;
        }

        public void setFixedDelayMs(long fixedDelayMs) {
            this.fixedDelayMs = fixedDelayMs;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public int getOverlapSeconds() {
            return overlapSeconds;
        }

        public void setOverlapSeconds(int overlapSeconds) {
            this.overlapSeconds = overlapSeconds;
        }

        public int getLockLeaseSeconds() {
            return lockLeaseSeconds;
        }

        public void setLockLeaseSeconds(int lockLeaseSeconds) {
            this.lockLeaseSeconds = lockLeaseSeconds;
        }
    }

    public static class Reindex {
        private int batchSize = 500;
        private boolean deleteOldIndex = true;
        private int lockLeaseSeconds = 60;

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public boolean isDeleteOldIndex() {
            return deleteOldIndex;
        }

        public void setDeleteOldIndex(boolean deleteOldIndex) {
            this.deleteOldIndex = deleteOldIndex;
        }

        public int getLockLeaseSeconds() {
            return lockLeaseSeconds;
        }

        public void setLockLeaseSeconds(int lockLeaseSeconds) {
            this.lockLeaseSeconds = lockLeaseSeconds;
        }
    }
}
