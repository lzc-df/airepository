package kdec.ierp8.showcloud.showapp.operate;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import kdec.ierp8.showcloud.showapp.common.XdOrgChargeHelper;
import kd.bos.context.RequestContext;
import kd.bos.dataentity.OperateOption;
import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.metadata.IDataEntityProperty;
import kd.bos.dataentity.metadata.dynamicobject.DynamicComplexProperty;
import kd.bos.dataentity.metadata.dynamicobject.DynamicObjectType;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.dlock.DLock;
import kd.bos.entity.ExtendedDataEntity;
import kd.bos.entity.RefEntityType;
import kd.bos.entity.operate.result.IOperateInfo;
import kd.bos.entity.operate.result.OperationResult;
import kd.bos.entity.plugin.AbstractOperationServicePlugIn;
import kd.bos.entity.plugin.AddValidatorsEventArgs;
import kd.bos.entity.plugin.PreparePropertysEventArgs;
import kd.bos.entity.plugin.args.AfterOperationArgs;
import kd.bos.entity.plugin.args.BeforeOperationArgs;
import kd.bos.entity.plugin.args.BeginOperationTransactionArgs;
import kd.bos.entity.plugin.args.RollbackOperationArgs;
import kd.bos.entity.validate.AbstractValidator;
import kd.bos.exception.ErrorCode;
import kd.bos.exception.KDBizException;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;
import kd.bos.orm.query.QCP;
import kd.bos.orm.query.QFilter;
import kd.bos.servicehelper.BusinessDataServiceHelper;
import kd.bos.servicehelper.QueryServiceHelper;
import kd.bos.servicehelper.TimeServiceHelper;
import kd.bos.servicehelper.operation.SaveServiceHelper;
import kd.bos.util.StringUtils;

/**
 * 人员申请单开始消毒操作插件（操作编码 kdec_start_disinfect）
 * <p>
 * 1. 校验规则（校验器阶段）：申请状态（kdec_xd_status）为“已审核”；当前日期为申请进入时间（kdec_apply_date）当天；
 *    操作人是申请进入车间（kdec_apply_workshop）的负责人，负责人判定统一调用集中封装的
 *    {@link XdOrgChargeHelper#isInCharge(long, long)}；按申请进入车间能匹配到版本状态为 latest 且组织分录包含该车间的消毒方案；
 *    任一不满足时取消操作并提示；
 * 2. 进入操作事务后重新读取申请单状态，不是“已审核”时抛出业务异常回滚，防止重复点击生成多张消毒记录单；
 * 3. 生成消毒记录单（kdec_xd_record）：申请人、申请进入车间、申请进入时间取自申请单，消毒方案为匹配到的方案，
 *    记录单号由保存操作触发编码规则生成（插件不拼接记录单号），数据状态置为“进行中”；
 * 4. 按方案等级分录顺序及每个等级下消毒步骤的顺序生成步骤分录，第一条消毒状态为 processing，其余为 unstarted；
 * 5. 将记录单标识回写申请单的消毒记录id（kdec_record_no），申请状态置为“消毒中”；记录单生成与申请单更新在同一事务内完成。
 * 插件不读写模板单据状态 billstatus。
 * </p>
 */
public class XdApplyStartDisinfectOpPlugin extends AbstractOperationServicePlugIn {

    private static final Log logger = LogFactory.getLog(XdApplyStartDisinfectOpPlugin.class);

    private static final String ENTITY_APPLY = "kdec_xd_apply";
    private static final String ENTITY_RECORD = "kdec_xd_record";
    private static final String ENTITY_SCHEME = "kdec_xd_scheme";

    private static final String KEY_STATUS = "kdec_xd_status";
    private static final String FIELD_APPLICANT = "kdec_applicant";
    private static final String FIELD_APPLY_WORKSHOP = "kdec_apply_workshop";
    private static final String FIELD_APPLY_DATE = "kdec_apply_date";
    private static final String FIELD_RECORD_NO = "kdec_record_no";

    private static final String FIELD_RECORD_SCHEME = "kdec_scheme";
    private static final String ENTRY_RECORD_STEP = "kdec_xd_record_step";
    private static final String FIELD_RECORD_LEVEL = "kdec_level";
    private static final String FIELD_RECORD_STEP = "kdec_step";
    private static final String FIELD_STEP_STATUS = "kdec_step_status";

    private static final String KEY_VERSION_STATUS = "kdec_version_status";
    private static final String ENTRY_SCHEME_LEVEL = "kdec_xd_scheme_level";
    private static final String ENTRY_SCHEME_STEP = "kdec_xd_scheme_step";
    private static final String ENTRY_SCHEME_ORG = "kdec_xd_scheme_org";
    private static final String FIELD_SCHEME_LEVEL = "kdec_level";
    private static final String FIELD_SCHEME_STEP = "kdec_step";
    private static final String FIELD_USE_ORG = "kdec_use_org";

    /** 申请状态：已审核 */
    private static final String STATUS_AUDITED = "audited";
    /** 申请状态：消毒中 */
    private static final String STATUS_DISINFECTING = "disinfecting";
    /** 记录单数据状态：进行中 */
    private static final String STATUS_PROCESSING = "processing";
    /** 步骤消毒状态：未进行 */
    private static final String STATUS_UNSTARTED = "unstarted";
    /** 方案版本状态：最新版本 */
    private static final String VERSION_LATEST = "latest";

    /** 行内码属性 */
    private static final String ROW_PROP_ID = "id";

    /** 事务内重新读取申请单时的字段：申请状态、申请进入车间、申请进入时间 */
    private static final String SELECT_APPLY_IN_TRANSACTION =
            "id,kdec_xd_status,kdec_apply_workshop,kdec_apply_date";
    /** 匹配方案时的查询字段 */
    private static final String SELECT_SCHEME_ID = "id";

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_STATUS_NOT_ALLOWED = "XdApplyStartDisinfectOpPlugin_0";
    private static final String RES_DATE_NOT_TODAY = "XdApplyStartDisinfectOpPlugin_1";
    private static final String RES_NOT_IN_CHARGE = "XdApplyStartDisinfectOpPlugin_2";
    private static final String RES_SCHEME_NOT_FOUND = "XdApplyStartDisinfectOpPlugin_3";
    private static final String RES_PROCESSING = "XdApplyStartDisinfectOpPlugin_4";
    private static final String RES_SAVE_FAILED = "XdApplyStartDisinfectOpPlugin_5";
    private static final String RES_STEP_EMPTY = "XdApplyStartDisinfectOpPlugin_6";

    private static final String ERROR_CODE_STATUS_NOT_ALLOWED = "kdec_xiaodusys.xdstartdisinfect_status_not_allowed";
    private static final String ERROR_CODE_SCHEME_NOT_FOUND = "kdec_xiaodusys.xdstartdisinfect_scheme_not_found";
    private static final String ERROR_CODE_STEP_EMPTY = "kdec_xiaodusys.xdstartdisinfect_step_empty";
    private static final String ERROR_CODE_SAVE_FAILED = "kdec_xiaodusys.xdstartdisinfect_save_failed";

    private static final String LOCK_PREFIX = "kdec_xiaodusys/kdec_xd_apply/start_disinfect/";
    private static final String LOCK_DESC = "人员申请单开始消毒锁";
    private static final long LOCK_WAIT_SECONDS = 5L;

    /** 本次开始消毒按申请单主键持有的分布式锁，操作结束（提交或回滚）后统一释放 */
    private final List<DLock> startLocks = new ArrayList<>();

    /**
     * 声明操作数据包需要加载的字段：申请状态、申请进入时间、申请人、申请进入车间、消毒记录id
     */
    @Override
    public void onPreparePropertys(PreparePropertysEventArgs e) {
        super.onPreparePropertys(e);
        List<String> fieldKeys = e.getFieldKeys();
        fieldKeys.add(KEY_STATUS);
        fieldKeys.add(FIELD_APPLY_DATE);
        fieldKeys.add(FIELD_APPLICANT);
        fieldKeys.add(FIELD_APPLY_WORKSHOP);
        fieldKeys.add(FIELD_RECORD_NO);
    }

    /**
     * 注册校验器：申请状态为“已审核”、当前日期为申请进入时间当天、操作人为申请进入车间负责人、
     * 按申请进入车间能匹配到最新版本的消毒方案，任一不满足时取消操作
     */
    @Override
    public void onAddValidators(AddValidatorsEventArgs e) {
        super.onAddValidators(e);
        // 匿名校验器：字段已在插件级 onPreparePropertys 中声明
        e.addValidator(new AbstractValidator() {
            @Override
            public void validate() {
                long userId = RequestContext.get().getCurrUserId();
                if (userId <= 0L) {
                    logger.warn("未获取到当前登录用户，人员申请单开始消毒按非负责人处理");
                }
                String today = TimeServiceHelper.formatDate(TimeServiceHelper.now());
                // 负责人判定与方案匹配结果按车间内码缓存，同一车间只查询一次，避免循环内重复访问数据库
                Map<Long, Boolean> chargeCache = new HashMap<>(4);
                Map<Long, Object> schemeCache = new HashMap<>(4);
                for (ExtendedDataEntity entity : getDataEntities()) {
                    DynamicObject dataEntity = entity.getDataEntity();
                    if (dataEntity == null) {
                        continue;
                    }
                    // 规则校验：只有“已审核”的申请单允许开始消毒
                    if (!STATUS_AUDITED.equals(dataEntity.getString(KEY_STATUS))) {
                        addErrorMessage(entity, ResManager.loadKDString("当前单据状态不允许开始消毒",
                                RES_STATUS_NOT_ALLOWED, RES_MODULE));
                        continue;
                    }
                    // 规则校验：当前日期必须是申请进入时间当天
                    if (!isApplyToday(dataEntity, today)) {
                        addErrorMessage(entity, ResManager.loadKDString("申请日期当天才能开始消毒",
                                RES_DATE_NOT_TODAY, RES_MODULE));
                        continue;
                    }
                    long workshopId = getWorkshopId(dataEntity);
                    // 规则校验：操作人必须是申请进入车间的负责人
                    Boolean inCharge = chargeCache.get(workshopId);
                    if (inCharge == null) {
                        inCharge = XdOrgChargeHelper.isInCharge(userId, workshopId);
                        chargeCache.put(workshopId, inCharge);
                    }
                    if (!inCharge) {
                        addErrorMessage(entity, ResManager.loadKDString("你不是申请进入车间的负责人，没有权限进行消毒！",
                                RES_NOT_IN_CHARGE, RES_MODULE));
                        continue;
                    }
                    // 规则校验：按申请进入车间必须能匹配到最新版本且包含该车间的消毒方案
                    if (!schemeCache.containsKey(workshopId)) {
                        schemeCache.put(workshopId, matchSchemeId(workshopId));
                    }
                    if (schemeCache.get(workshopId) == null) {
                        addErrorMessage(entity, ResManager.loadKDString("未找到匹配的消毒方案",
                                RES_SCHEME_NOT_FOUND, RES_MODULE));
                    } else if (logger.isDebugEnabled()) {
                        logger.debug(String.format("人员申请单[%s]开始消毒校验通过，匹配方案[%s]",
                                dataEntity.getPkValue(), schemeCache.get(workshopId)));
                    }
                }
            }
        });
    }

    /**
     * 事务开始前：按申请单主键获取分布式锁，防止重复或并发点击生成多张消毒记录单
     */
    @Override
    public void beforeExecuteOperationTransaction(BeforeOperationArgs e) {
        super.beforeExecuteOperationTransaction(e);
        DynamicObject[] dataEntities = e.getDataEntities();
        if (dataEntities == null || dataEntities.length == 0) {
            return;
        }
        for (DynamicObject dataEntity : dataEntities) {
            if (dataEntity == null) {
                continue;
            }
            DLock startLock = DLock.createReentrant(LOCK_PREFIX + dataEntity.getPkValue(), LOCK_DESC);
            boolean locked = startLock.tryLock(LOCK_WAIT_SECONDS);
            if (!locked) {
                releaseStartLocks();
                cancelOperation(e, "单据正在处理中，请稍后再试", RES_PROCESSING);
                return;
            }
            startLocks.add(startLock);
        }
    }

    /**
     * 操作成功结束后释放分布式锁
     */
    @Override
    public void afterExecuteOperationTransaction(AfterOperationArgs e) {
        super.afterExecuteOperationTransaction(e);
        releaseStartLocks();
    }

    /**
     * 事务回滚后释放分布式锁，允许用户重新发起开始消毒
     */
    @Override
    public void rollbackOperation(RollbackOperationArgs e) {
        super.rollbackOperation(e);
        releaseStartLocks();
    }

    /**
     * 事务内：重新读取申请单状态后生成消毒记录单，并回写申请单的消毒记录id与申请状态
     */
    @Override
    public void beginOperationTransaction(BeginOperationTransactionArgs e) {
        super.beginOperationTransaction(e);
        DynamicObject[] dataEntities = e.getDataEntities();
        if (dataEntities == null) {
            return;
        }
        for (DynamicObject dataEntity : dataEntities) {
            if (dataEntity == null) {
                continue;
            }
            startDisinfect(dataEntity);
        }
    }

    /**
     * 开始消毒单个申请单：
     * 1. 事务内重新读取申请单的申请状态，不是“已审核”时抛出业务异常回滚；
     * 2. 按申请进入车间匹配消毒方案，无匹配方案时抛出业务异常回滚；
     * 3. 生成消毒记录单与步骤分录，通过保存操作触发编码规则生成记录单号；
     * 4. 将记录单标识回写申请单并置为“消毒中”，与记录单生成在同一事务内完成。
     */
    private void startDisinfect(DynamicObject dataEntity) {
        Object applyPk = dataEntity.getPkValue();
        DynamicObject dbApply = BusinessDataServiceHelper.loadSingle(applyPk, ENTITY_APPLY, SELECT_APPLY_IN_TRANSACTION);
        boolean started = dbApply == null || !STATUS_AUDITED.equals(dbApply.getString(KEY_STATUS));
        if (started) {
            logger.warn(String.format("人员申请单[%s]事务内读取到的申请状态不允许开始消毒，操作已回滚", applyPk));
            throw new KDBizException(new ErrorCode(ERROR_CODE_STATUS_NOT_ALLOWED,
                    ResManager.loadKDString("当前单据状态不允许开始消毒", RES_STATUS_NOT_ALLOWED, RES_MODULE)));
        }

        long workshopId = getWorkshopId(dbApply);
        Object schemeId = matchSchemeId(workshopId);
        if (schemeId == null) {
            logger.warn(String.format("人员申请单[%s]未找到申请进入车间[%s]匹配的消毒方案，操作已回滚", applyPk, workshopId));
            throw new KDBizException(new ErrorCode(ERROR_CODE_SCHEME_NOT_FOUND,
                    ResManager.loadKDString("未找到匹配的消毒方案", RES_SCHEME_NOT_FOUND, RES_MODULE)));
        }
        DynamicObject scheme = BusinessDataServiceHelper.loadSingle(schemeId, ENTITY_SCHEME);
        if (scheme == null) {
            throw new KDBizException(new ErrorCode(ERROR_CODE_SCHEME_NOT_FOUND,
                    ResManager.loadKDString("未找到匹配的消毒方案", RES_SCHEME_NOT_FOUND, RES_MODULE)));
        }

        DynamicObject record = BusinessDataServiceHelper.newDynamicObject(ENTITY_RECORD);
        record.set(FIELD_APPLICANT, loadRefObject(record, FIELD_APPLICANT, getPkValue(dataEntity, FIELD_APPLICANT)));
        record.set(FIELD_APPLY_WORKSHOP,
                loadRefObject(record, FIELD_APPLY_WORKSHOP, getPkValue(dbApply, FIELD_APPLY_WORKSHOP)));
        record.set(FIELD_APPLY_DATE, dbApply.getDate(FIELD_APPLY_DATE));
        record.set(FIELD_RECORD_SCHEME, loadRefObject(record, FIELD_RECORD_SCHEME, schemeId));
        record.set(KEY_STATUS, STATUS_PROCESSING);

        int stepCount = buildRecordSteps(record, scheme);
        if (stepCount == 0) {
            throw new KDBizException(new ErrorCode(ERROR_CODE_STEP_EMPTY,
                    ResManager.loadKDString("消毒方案未配置消毒步骤，无法开始消毒", RES_STEP_EMPTY, RES_MODULE)));
        }

        // 通过保存操作落库：由保存操作上的编码规则插件生成记录单号，插件不拼接或写入记录单号
        OperationResult saveResult = SaveServiceHelper.saveOperate(ENTITY_RECORD,
                new DynamicObject[]{record}, OperateOption.create());
        if (saveResult == null || !saveResult.isSuccess()) {
            throw new KDBizException(new ErrorCode(ERROR_CODE_SAVE_FAILED,
                    ResManager.loadKDString("消毒记录单保存失败", RES_SAVE_FAILED, RES_MODULE) + buildErrorMessage(saveResult)));
        }

        // 保存操作在内置的数据包上分配内码，传入对象的内码仍为 0，记录单标识从操作结果中取
        Object recordId = saveResult.getSuccessPkIds().isEmpty() ? record.getPkValue() : saveResult.getSuccessPkIds().get(0);
        dataEntity.set(FIELD_RECORD_NO, String.valueOf(recordId));
        dataEntity.set(KEY_STATUS, STATUS_DISINFECTING);
        SaveServiceHelper.update(new DynamicObject[]{dataEntity});
        logger.info(String.format("人员申请单[%s]开始消毒成功，生成消毒记录单[%s]，共[%s]个消毒步骤",
                applyPk, recordId, stepCount));
    }

    /**
     * 按方案等级分录顺序及每个等级下消毒步骤的顺序生成记录单步骤分录：
     * 消毒等级与消毒步骤由方案带出，第一条消毒状态为 processing，其余为 unstarted
     *
     * @param record 新生成的消毒记录单
     * @param scheme 匹配到的消毒方案（结构化数据包，含等级分录与步骤子单据体）
     * @return 生成的步骤分录行数
     */
    private int buildRecordSteps(DynamicObject record, DynamicObject scheme) {
        DynamicObjectCollection levelRows = scheme.getDynamicObjectCollection(ENTRY_SCHEME_LEVEL);
        if (levelRows == null || levelRows.size() == 0) {
            return 0;
        }
        DynamicObjectCollection recordSteps = record.getDynamicObjectCollection(ENTRY_RECORD_STEP);
        DynamicObjectType stepRowType = recordSteps.getDynamicObjectType();
        int stepCount = 0;
        for (DynamicObject levelRow : levelRows) {
            if (levelRow == null) {
                continue;
            }
            Long levelPk = toLong(getPkValue(levelRow, FIELD_SCHEME_LEVEL));
            DynamicObjectCollection levelSteps = levelRow.getDynamicObjectCollection(ENTRY_SCHEME_STEP);
            if (levelPk == null || levelSteps == null) {
                continue;
            }
            for (DynamicObject stepRow : levelSteps) {
                Object stepPk = getPkValue(stepRow, FIELD_SCHEME_STEP);
                if (stepPk == null) {
                    continue;
                }
                DynamicObject recordStep = recordSteps.addNew();
                recordStep.set(FIELD_RECORD_LEVEL, loadRefObject(stepRowType, FIELD_RECORD_LEVEL, levelPk));
                recordStep.set(FIELD_RECORD_STEP, loadRefObject(stepRowType, FIELD_RECORD_STEP, stepPk));
                recordStep.set(FIELD_STEP_STATUS, stepCount == 0 ? STATUS_PROCESSING : STATUS_UNSTARTED);
                stepCount++;
            }
        }
        return stepCount;
    }

    /**
     * 将主键数值统一转换为 Long，便于作为分组映射的键比较；无法识别时返回 null
     */
    private Long toLong(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : null;
    }

    /**
     * 按申请进入车间匹配消毒方案：版本状态为 latest 且组织分录使用组织包含该车间，返回首个匹配方案的标识
     *
     * @param workshopId 申请进入车间内码
     * @return 匹配到的方案标识，无匹配方案时返回 null
     */
    private Object matchSchemeId(long workshopId) {
        if (workshopId <= 0L) {
            return null;
        }
        // 查询结果为只读扁平对象，仅用于读取方案标识，不用于保存
        DynamicObject schemeRow = QueryServiceHelper.queryOne(ENTITY_SCHEME, SELECT_SCHEME_ID, new QFilter[]{
                new QFilter(KEY_VERSION_STATUS, QCP.equals, VERSION_LATEST),
                new QFilter(ENTRY_SCHEME_ORG + "." + FIELD_USE_ORG, QCP.equals, workshopId)});
        return schemeRow == null ? null : schemeRow.get(ROW_PROP_ID);
    }

    /**
     * 判断当前日期是否为申请进入时间当天
     */
    private boolean isApplyToday(DynamicObject dataEntity, String today) {
        Date applyDate = dataEntity.getDate(FIELD_APPLY_DATE);
        if (applyDate == null) {
            return false;
        }
        return today.equals(TimeServiceHelper.formatDate(applyDate));
    }

    /**
     * 读取申请单上申请进入车间的组织内码；未选择车间时返回 0
     */
    private long getWorkshopId(DynamicObject dataEntity) {
        Object pkValue = getPkValue(dataEntity, FIELD_APPLY_WORKSHOP);
        return pkValue instanceof Number ? ((Number) pkValue).longValue() : 0L;
    }

    /**
     * 读取基础资料字段的主键：基础资料值不是 Long，统一通过 getPkValue() 转换，禁止直接对基础资料值调用 getLong
     */
    private Object getPkValue(DynamicObject dataEntity, String propertyKey) {
        DynamicObject basedata = dataEntity.getDynamicObject(propertyKey);
        return basedata == null ? null : basedata.getPkValue();
    }

    /**
     * 按目标对象上字段的引用实体类型加载基础资料对象，避免直接赋值时实体类型不一致
     *
     * @param owner      目标对象（单据表头或分录行），用于取字段的引用实体类型
     * @param propertyKey 目标对象上的基础资料字段标识
     * @param pkValue    基础资料主键
     * @return 基础资料对象，主键为空或字段不是基础资料字段时返回 null
     */
    private DynamicObject loadRefObject(DynamicObject owner, String propertyKey, Object pkValue) {
        return pkValue == null ? null : loadRefObject(owner.getDynamicObjectType(), propertyKey, pkValue);
    }

    /**
     * 按目标行类型上字段的引用实体类型加载基础资料对象
     */
    private DynamicObject loadRefObject(DynamicObjectType ownerType, String propertyKey, Object pkValue) {
        if (pkValue == null) {
            return null;
        }
        IDataEntityProperty property = ownerType.getProperty(propertyKey);
        if (property instanceof DynamicComplexProperty) {
            RefEntityType refType = (RefEntityType) ((DynamicComplexProperty) property).getComplexType();
            return BusinessDataServiceHelper.loadSingleFromCache(pkValue, refType);
        }
        return null;
    }

    /**
     * 拼接保存操作返回的错误信息，无具体错误信息时返回空串
     */
    private String buildErrorMessage(OperationResult result) {
        if (result == null) {
            return "";
        }
        List<String> messages = new ArrayList<>();
        List<IOperateInfo> errorInfos = result.getAllErrorOrValidateInfo();
        if (errorInfos != null) {
            for (IOperateInfo errorInfo : errorInfos) {
                if (errorInfo != null && !StringUtils.isBlank(errorInfo.getMessage())) {
                    messages.add(errorInfo.getMessage());
                }
            }
        }
        return messages.isEmpty() ? "" : "：" + String.join("；", messages);
    }

    /**
     * 取消操作并提示指定资源键对应的信息
     */
    private void cancelOperation(BeforeOperationArgs e, String message, String resKey) {
        e.setCancel(true);
        e.setCancelMessage(ResManager.loadKDString(message, resKey, RES_MODULE));
    }

    /**
     * 释放本次开始消毒持有的全部分布式锁（幂等）
     */
    private void releaseStartLocks() {
        for (DLock startLock : startLocks) {
            startLock.unlock();
        }
        startLocks.clear();
    }
}
