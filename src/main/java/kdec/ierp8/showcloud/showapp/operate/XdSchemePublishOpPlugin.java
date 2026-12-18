package kdec.ierp8.showcloud.showapp.operate;

import java.util.ArrayList;
import java.util.List;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.metadata.IDataEntityProperty;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.dlock.DLock;
import kd.bos.entity.plugin.AbstractOperationServicePlugIn;
import kd.bos.entity.plugin.PreparePropertysEventArgs;
import kd.bos.entity.plugin.args.AfterOperationArgs;
import kd.bos.entity.plugin.args.BeforeOperationArgs;
import kd.bos.entity.plugin.args.BeginOperationTransactionArgs;
import kd.bos.entity.plugin.args.RollbackOperationArgs;
import kd.bos.exception.ErrorCode;
import kd.bos.exception.KDBizException;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.orm.query.QFilter;
import kd.bos.servicehelper.BusinessDataServiceHelper;
import kd.bos.servicehelper.QueryServiceHelper;
import kd.bos.servicehelper.operation.SaveServiceHelper;

/**
 * 消毒方案发布操作插件（操作：kdec_publish_scheme）
 * 1. 仅版本状态为 latest（最新版本）的方案允许发布，历史版本取消操作并提示“历史版本不允许发布”；
 * 2. 进入操作事务后重新读取方案的版本号与版本状态，再查询消毒记录单是否引用了当前方案；
 * 3. 未被引用：直接保存本次修改，版本号与版本状态保持不变；新增方案首次发布时版本号置为 1、版本状态置为 latest；
 * 4. 已被引用：另存为编码、名称与原方案相同的新方案，复制本次修改后的等级分录与步骤子单据体，
 *    组织分录沿用原方案已分配的使用组织，版本号 = 原方案版本号 + 1，版本状态置为 latest，并将原方案置为 history；
 * 5. 以方案主键为粒度持有分布式锁直至操作结束，防止重复或并发发布产生重复版本。
 */
public class XdSchemePublishOpPlugin extends AbstractOperationServicePlugIn {

    private static final Log logger = LogFactory.getLog(XdSchemePublishOpPlugin.class);

    private static final String ENTITY_SCHEME = "kdec_xd_scheme";
    private static final String ENTITY_RECORD = "kdec_xd_record";

    private static final String KEY_NUMBER = "number";
    private static final String KEY_NAME = "name";
    private static final String FIELD_VERSION = "kdec_version";
    private static final String FIELD_VERSION_STATUS = "kdec_version_status";
    private static final String FIELD_RECORD_SCHEME = "kdec_scheme";

    private static final String ENTRY_LEVEL = "kdec_xd_scheme_level";
    private static final String ENTRY_STEP = "kdec_xd_scheme_step";
    private static final String ENTRY_ORG = "kdec_xd_scheme_org";

    private static final String STATUS_LATEST = "latest";
    private static final String STATUS_HISTORY = "history";

    /** 复制分录时需要跳过的行内码与行号属性，由保存时自动生成 */
    private static final String ROW_PROP_ID = "id";
    private static final String ROW_PROP_SEQ = "seq";

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_HISTORY_NOT_PUBLISH = "XdSchemePublishOpPlugin_0";
    private static final String RES_PUBLISHING = "XdSchemePublishOpPlugin_1";
    private static final String RES_SCHEME_NOT_FOUND = "XdSchemePublishOpPlugin_2";

    private static final String ERROR_CODE_NOT_LATEST = "kdec_xiaodusys.xdschemepublish_not_latest";
    private static final String ERROR_CODE_NOT_FOUND = "kdec_xiaodusys.xdschemepublish_not_found";

    private static final String LOCK_PREFIX = "kdec_xiaodusys/kdec_xd_scheme/publish/";
    private static final String LOCK_DESC = "消毒方案发布锁";
    private static final long LOCK_WAIT_SECONDS = 5L;

    /** 新增方案首次发布时的版本号 */
    private static final int FIRST_VERSION = 1;

    /** 本次发布按方案主键持有的分布式锁，操作结束（提交或回滚）后统一释放 */
    private final List<DLock> publishLocks = new ArrayList<>();

    /**
     * 声明发布逻辑依赖的字段，确保按内码执行操作时数据包中包含版本信息与各分录
     */
    @Override
    public void onPreparePropertys(PreparePropertysEventArgs e) {
        super.onPreparePropertys(e);
        List<String> fieldKeys = e.getFieldKeys();
        fieldKeys.add(KEY_NUMBER);
        fieldKeys.add(KEY_NAME);
        fieldKeys.add(FIELD_VERSION);
        fieldKeys.add(FIELD_VERSION_STATUS);
        fieldKeys.add(ENTRY_LEVEL);
        // 步骤子单据体嵌套在等级分录下，需按“父分录.子单据体”加载
        fieldKeys.add(ENTRY_LEVEL + "." + ENTRY_STEP);
        fieldKeys.add(ENTRY_ORG);
    }

    /**
     * 事务开始前：按方案主键获取分布式锁，并校验数据包中的版本状态，不满足条件时取消操作
     */
    @Override
    public void beforeExecuteOperationTransaction(BeforeOperationArgs e) {
        super.beforeExecuteOperationTransaction(e);
        DynamicObject[] dataEntities = e.getDataEntities();
        if (dataEntities == null || dataEntities.length == 0) {
            return;
        }
        for (DynamicObject dataEntity : dataEntities) {
            Object pkValue = dataEntity.getPkValue();
            DLock publishLock = DLock.createReentrant(LOCK_PREFIX + pkValue, LOCK_DESC);
            boolean locked = publishLock.tryLock(LOCK_WAIT_SECONDS);
            if (!locked) {
                releasePublishLocks();
                cancelOperation(e, "方案正在发布中，请稍后再试", RES_PUBLISHING);
                return;
            }
            publishLocks.add(publishLock);
            if (!canPublish(dataEntity.getString(FIELD_VERSION_STATUS), dataEntity.getInt(FIELD_VERSION))) {
                releasePublishLocks();
                cancelOperation(e, "历史版本不允许发布", RES_HISTORY_NOT_PUBLISH);
                return;
            }
        }
    }

    /**
     * 事务内：重新读取方案的版本号与版本状态后，按是否被消毒记录单引用决定直接保存还是另存新版本
     */
    @Override
    public void beginOperationTransaction(BeginOperationTransactionArgs e) {
        super.beginOperationTransaction(e);
        DynamicObject[] dataEntities = e.getDataEntities();
        if (dataEntities == null) {
            return;
        }
        for (DynamicObject dataEntity : dataEntities) {
            publishScheme(dataEntity);
        }
    }

    /**
     * 操作成功结束后释放分布式锁
     */
    @Override
    public void afterExecuteOperationTransaction(AfterOperationArgs e) {
        super.afterExecuteOperationTransaction(e);
        releasePublishLocks();
    }

    /**
     * 事务回滚后释放分布式锁，允许用户重新发起发布
     */
    @Override
    public void rollbackOperation(RollbackOperationArgs e) {
        super.rollbackOperation(e);
        releasePublishLocks();
    }

    /**
     * 发布单个方案：以事务内读取的版本号与版本状态为准
     * 1. 事务内读取到的版本状态不允许发布时抛出业务异常，回滚操作并提示；
     * 2. 未被消毒记录单引用：直接保存本次修改，首次发布时版本号置为 1、版本状态置为 latest；
     * 3. 已被引用：另存为新版本（版本号 + 1），并把原方案版本状态置为 history。
     */
    private void publishScheme(DynamicObject dataEntity) {
        Object pkValue = dataEntity.getPkValue();
        DynamicObject dbScheme = BusinessDataServiceHelper.loadSingle(pkValue, ENTITY_SCHEME);
        if (dbScheme == null) {
            throw new KDBizException(new ErrorCode(ERROR_CODE_NOT_FOUND,
                    ResManager.loadKDString("消毒方案不存在或已被删除，无法发布", RES_SCHEME_NOT_FOUND, RES_MODULE)));
        }
        int dbVersion = dbScheme.getInt(FIELD_VERSION);
        String dbStatus = dbScheme.getString(FIELD_VERSION_STATUS);
        if (!canPublish(dbStatus, dbVersion)) {
            logger.warn(String.format("消毒方案[%s]事务内读取到的版本状态为[%s]，不允许发布", pkValue, dbStatus));
            throw new KDBizException(new ErrorCode(ERROR_CODE_NOT_LATEST,
                    ResManager.loadKDString("历史版本不允许发布", RES_HISTORY_NOT_PUBLISH, RES_MODULE)));
        }

        boolean referenced = QueryServiceHelper.exists(ENTITY_RECORD,
                new QFilter[]{new QFilter(FIELD_RECORD_SCHEME, "=", pkValue)});
        if (!referenced) {
            publishWithoutReference(dataEntity, dbVersion);
            return;
        }
        publishAsNewVersion(dataEntity, dbScheme, dbVersion);
    }

    /**
     * 未被引用时：保存本次修改；新增方案首次发布时版本号置为 1、版本状态置为 latest，其余情况保持不变
     */
    private void publishWithoutReference(DynamicObject dataEntity, int dbVersion) {
        if (dbVersion <= 0) {
            dataEntity.set(FIELD_VERSION, FIRST_VERSION);
            dataEntity.set(FIELD_VERSION_STATUS, STATUS_LATEST);
        }
        SaveServiceHelper.save(new DynamicObject[]{dataEntity});
        logger.info(String.format("消毒方案[%s]未被引用，已按原版本保存", dataEntity.getPkValue()));
    }

    /**
     * 已被引用时：另存为编码、名称相同的新方案，版本号为原版本号 + 1、版本状态为 latest，
     * 复制本次修改后的等级分录与步骤子单据体，组织分录沿用原方案已分配的使用组织；原方案版本状态置为 history
     */
    private void publishAsNewVersion(DynamicObject dataEntity, DynamicObject dbScheme, int dbVersion) {
        DynamicObject newScheme = BusinessDataServiceHelper.newDynamicObject(ENTITY_SCHEME);
        newScheme.set(KEY_NUMBER, dataEntity.getString(KEY_NUMBER));
        newScheme.set(KEY_NAME, dataEntity.getString(KEY_NAME));
        newScheme.set(FIELD_VERSION, dbVersion + 1);
        newScheme.set(FIELD_VERSION_STATUS, STATUS_LATEST);

        copyEntryRows(dataEntity.getDynamicObjectCollection(ENTRY_LEVEL), newScheme.getDynamicObjectCollection(ENTRY_LEVEL));
        copyEntryRows(dbScheme.getDynamicObjectCollection(ENTRY_ORG), newScheme.getDynamicObjectCollection(ENTRY_ORG));
        SaveServiceHelper.save(new DynamicObject[]{newScheme});

        dbScheme.set(FIELD_VERSION_STATUS, STATUS_HISTORY);
        SaveServiceHelper.update(new DynamicObject[]{dbScheme});
        logger.info(String.format("消毒方案[%s]已被引用，已另存为新版本[%s]，版本号[%s]，原方案置为历史版本",
                dbScheme.getPkValue(), newScheme.getPkValue(), newScheme.getInt(FIELD_VERSION)));
    }

    /**
     * 逐行复制分录：跳过行内码与行号（由保存时自动生成），子单据体集合递归复制，其余字段按属性名原样复制
     */
    private void copyEntryRows(DynamicObjectCollection source, DynamicObjectCollection target) {
        if (source == null || target == null) {
            return;
        }
        for (DynamicObject sourceRow : source) {
            DynamicObject targetRow = target.addNew();
            for (IDataEntityProperty property : sourceRow.getDynamicObjectType().getProperties()) {
                String propertyName = property.getName();
                if (ROW_PROP_ID.equals(propertyName) || ROW_PROP_SEQ.equals(propertyName)) {
                    continue;
                }
                Object value = sourceRow.get(propertyName);
                if (value instanceof DynamicObjectCollection) {
                    copyEntryRows((DynamicObjectCollection) value, targetRow.getDynamicObjectCollection(propertyName));
                    continue;
                }
                targetRow.set(propertyName, value);
            }
        }
    }

    /**
     * 判断方案当前是否允许发布：版本状态为 latest，或为尚未发布过的新增方案（版本号为空且版本状态为空）
     */
    private boolean canPublish(String versionStatus, int version) {
        if (STATUS_LATEST.equals(versionStatus)) {
            return true;
        }
        return version <= 0 && (versionStatus == null || versionStatus.trim().isEmpty());
    }

    /**
     * 取消操作并提示指定资源键对应的信息
     */
    private void cancelOperation(BeforeOperationArgs e, String message, String resKey) {
        e.setCancel(true);
        e.setCancelMessage(ResManager.loadKDString(message, resKey, RES_MODULE));
    }

    /**
     * 释放本次发布持有的全部分布式锁（幂等）
     */
    private void releasePublishLocks() {
        for (DLock publishLock : publishLocks) {
            publishLock.unlock();
        }
        publishLocks.clear();
    }
}
