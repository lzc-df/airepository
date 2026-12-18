package kdec.ierp8.showcloud.showapp.operate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.dlock.DLock;
import kd.bos.entity.ExtendedDataEntity;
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
import kd.bos.servicehelper.operation.SaveServiceHelper;
import kd.bos.util.StringUtils;

/**
 * 消毒记录单完成操作插件（操作编码 kdec_finish_step，操作类型 donothing）
 * 1. 校验：定位步骤分录（kdec_xd_record_step）中消毒状态（kdec_step_status）为 processing 的当前行，
 *    不存在进行中的步骤时提示并取消操作；当前行的消毒照片（kdec_photo）为空时提示“请先上传消毒照片”并取消操作；
 * 2. 事务内以数据库中的步骤状态为准重新定位当前行：将当前行置为 finished，存在下一条分录时将其置为 processing；
 * 3. 当当前行为最后一条分录时，将消毒记录单数据状态（kdec_xd_status）置为 finished，
 *    并通过人员申请单的消毒记录id（kdec_record_no）找到对应申请单，将其单据状态（kdec_xd_status）置为 finished（已完成消毒）；
 * 4. 完成操作为 donothing 类型，不保存数据包，单据变更由插件在事务内显式更新；
 *    以记录单主键为粒度持有分布式锁直至操作结束，防止重复点击或并发完成跳过步骤。
 */
public class XdRecordFinishStepOpPlugin extends AbstractOperationServicePlugIn {

    private static final Log logger = LogFactory.getLog(XdRecordFinishStepOpPlugin.class);

    private static final String ENTITY_RECORD = "kdec_xd_record";
    private static final String ENTITY_APPLY = "kdec_xd_apply";

    private static final String KEY_BILLNO = "billno";
    /** 记录单数据状态 / 申请单单据状态（两张单据同名字段） */
    private static final String KEY_STATUS = "kdec_xd_status";
    private static final String ENTRY_STEP = "kdec_xd_record_step";
    private static final String FIELD_STEP_STATUS = "kdec_step_status";
    private static final String FIELD_PHOTO = "kdec_photo";
    /** 人员申请单上的消毒记录id */
    private static final String FIELD_APPLY_RECORD_NO = "kdec_record_no";

    private static final String STATUS_PROCESSING = "processing";
    private static final String STATUS_FINISHED = "finished";

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_PHOTO_EMPTY = "XdRecordFinishStepOpPlugin_0";
    private static final String RES_NO_PROCESSING_STEP = "XdRecordFinishStepOpPlugin_1";
    private static final String RES_RECORD_NOT_FOUND = "XdRecordFinishStepOpPlugin_2";
    private static final String RES_PROCESSING_LOCKED = "XdRecordFinishStepOpPlugin_3";

    private static final String ERROR_CODE_NO_PROCESSING_STEP = "kdec_xiaodusys.xdrecordfinish_no_processing_step";
    private static final String ERROR_CODE_PHOTO_EMPTY = "kdec_xiaodusys.xdrecordfinish_photo_empty";
    private static final String ERROR_CODE_RECORD_NOT_FOUND = "kdec_xiaodusys.xdrecordfinish_record_not_found";

    private static final String LOCK_PREFIX = "kdec_xiaodusys/kdec_xd_record/finish_step/";
    private static final String LOCK_DESC = "消毒记录单完成步骤锁";
    private static final long LOCK_WAIT_SECONDS = 5L;

    private static final String APPLY_SELECT_FIELDS = "id,billno," + KEY_STATUS + "," + FIELD_APPLY_RECORD_NO;

    /** 本次操作按记录单主键持有的分布式锁，操作结束（提交或回滚）后统一释放 */
    private final List<DLock> finishLocks = new ArrayList<>();

    /**
     * 声明完成逻辑依赖的字段，确保按内码执行操作时数据包中包含单据编号、数据状态与步骤分录
     */
    @Override
    public void onPreparePropertys(PreparePropertysEventArgs e) {
        super.onPreparePropertys(e);
        List<String> fieldKeys = e.getFieldKeys();
        fieldKeys.add(KEY_BILLNO);
        fieldKeys.add(KEY_STATUS);
        fieldKeys.add(ENTRY_STEP);
        fieldKeys.add(ENTRY_STEP + "." + FIELD_STEP_STATUS);
        fieldKeys.add(ENTRY_STEP + "." + FIELD_PHOTO);
    }

    /**
     * 注册校验器：数据包中不存在进行中的步骤时取消操作；当前步骤的消毒照片为空时提示“请先上传消毒照片”并取消操作
     */
    @Override
    public void onAddValidators(AddValidatorsEventArgs e) {
        super.onAddValidators(e);
        // 匿名校验器：字段已在插件级 onPreparePropertys 中声明
        e.addValidator(new AbstractValidator() {
            @Override
            public void validate() {
                for (ExtendedDataEntity entity : getDataEntities()) {
                    DynamicObject dataEntity = entity.getDataEntity();
                    if (dataEntity == null) {
                        continue;
                    }
                    DynamicObject currentRow = findProcessingRow(dataEntity.getDynamicObjectCollection(ENTRY_STEP));
                    if (currentRow == null) {
                        addErrorMessage(entity, ResManager.loadKDString("当前单据没有进行中的消毒步骤，无法完成",
                                RES_NO_PROCESSING_STEP, RES_MODULE));
                        continue;
                    }
                    if (isPhotoEmpty(currentRow.get(FIELD_PHOTO))) {
                        addErrorMessage(entity, ResManager.loadKDString("请先上传消毒照片",
                                RES_PHOTO_EMPTY, RES_MODULE));
                    }
                }
            }
        });
    }

    /**
     * 事务开始前：按记录单主键获取分布式锁，获取失败时取消操作并提示稍后再试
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
            DLock finishLock = DLock.createReentrant(LOCK_PREFIX + dataEntity.getPkValue(), LOCK_DESC);
            boolean locked = finishLock.tryLock(LOCK_WAIT_SECONDS);
            if (!locked) {
                releaseFinishLocks();
                cancelOperation(e, RES_PROCESSING_LOCKED);
                return;
            }
            finishLocks.add(finishLock);
        }
    }

    /**
     * 事务内：以数据库中的步骤状态为准推进当前步骤，最后一步完成时联动记录单与申请单的完成状态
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
            finishStep(dataEntity.getPkValue());
        }
    }

    /**
     * 操作成功结束后释放分布式锁
     */
    @Override
    public void afterExecuteOperationTransaction(AfterOperationArgs e) {
        super.afterExecuteOperationTransaction(e);
        releaseFinishLocks();
    }

    /**
     * 事务回滚后释放分布式锁，允许用户修正后重新发起完成
     */
    @Override
    public void rollbackOperation(RollbackOperationArgs e) {
        super.rollbackOperation(e);
        releaseFinishLocks();
    }

    /**
     * 完成单张记录单的当前步骤：
     * 1. 事务内重新读取记录单，按数据库中的步骤状态定位进行中的行；不存在时抛出业务异常回滚操作，防止重复点击跳过步骤；
     * 2. 当前行的消毒照片为空时抛出业务异常回滚操作；
     * 3. 当前行置为已完成，存在下一条分录时将其置为进行中；
     * 4. 当前行为最后一条分录时，记录单数据状态置为已完成，并将对应人员申请单的单据状态置为已完成消毒。
     *
     * @param recordPk 消毒记录单主键
     */
    private void finishStep(Object recordPk) {
        DynamicObject dbRecord = BusinessDataServiceHelper.loadSingle(recordPk, ENTITY_RECORD);
        if (dbRecord == null) {
            throw new KDBizException(new ErrorCode(ERROR_CODE_RECORD_NOT_FOUND,
                    ResManager.loadKDString("消毒记录单不存在或已被删除，无法完成步骤",
                            RES_RECORD_NOT_FOUND, RES_MODULE)));
        }

        DynamicObjectCollection stepRows = dbRecord.getDynamicObjectCollection(ENTRY_STEP);
        int currentIndex = indexOfProcessingRow(stepRows);
        if (currentIndex < 0) {
            logger.warn(String.format("消毒记录单[%s]事务内读取到的步骤状态中没有进行中的步骤，已取消完成", recordPk));
            throw new KDBizException(new ErrorCode(ERROR_CODE_NO_PROCESSING_STEP,
                    ResManager.loadKDString("当前单据没有进行中的消毒步骤，无法完成",
                            RES_NO_PROCESSING_STEP, RES_MODULE)));
        }
        DynamicObject currentRow = stepRows.get(currentIndex);
        if (isPhotoEmpty(currentRow.get(FIELD_PHOTO))) {
            throw new KDBizException(new ErrorCode(ERROR_CODE_PHOTO_EMPTY,
                    ResManager.loadKDString("请先上传消毒照片", RES_PHOTO_EMPTY, RES_MODULE)));
        }

        currentRow.set(FIELD_STEP_STATUS, STATUS_FINISHED);
        int nextIndex = currentIndex + 1;
        boolean isLastStep = nextIndex >= stepRows.size();
        if (!isLastStep) {
            stepRows.get(nextIndex).set(FIELD_STEP_STATUS, STATUS_PROCESSING);
        } else {
            dbRecord.set(KEY_STATUS, STATUS_FINISHED);
            finishApplyBills(dbRecord);
        }
        SaveServiceHelper.update(new DynamicObject[]{dbRecord});

        if (logger.isDebugEnabled()) {
            logger.debug(String.format("消毒记录单[%s]第[%s]步已完成，是否最后一步：%s",
                    recordPk, currentIndex + 1, isLastStep));
        }
    }

    /**
     * 最后一步完成时，通过申请单的消毒记录id（kdec_record_no）找到对应人员申请单，将其单据状态置为已完成消毒
     * 消毒记录id按记录单主键匹配，兼容按记录单编号回写的情形
     *
     * @param dbRecord 事务内读取的消毒记录单
     */
    private void finishApplyBills(DynamicObject dbRecord) {
        QFilter recordFilter = new QFilter(FIELD_APPLY_RECORD_NO, QCP.equals, String.valueOf(dbRecord.getPkValue()));
        String billNo = dbRecord.getString(KEY_BILLNO);
        if (!StringUtils.isBlank(billNo) && !billNo.equals(String.valueOf(dbRecord.getPkValue()))) {
            recordFilter = recordFilter.or(new QFilter(FIELD_APPLY_RECORD_NO, QCP.equals, billNo));
        }
        DynamicObject[] applyBills = BusinessDataServiceHelper.load(ENTITY_APPLY, APPLY_SELECT_FIELDS,
                new QFilter[]{recordFilter});
        if (applyBills == null || applyBills.length == 0) {
            logger.info(String.format("消毒记录单[%s]未找到关联的人员申请单，跳过申请单状态回写", dbRecord.getPkValue()));
            return;
        }

        // 仅更新尚未完成的申请单，避免无意义的重复写入
        List<DynamicObject> pendingBills = new ArrayList<>();
        for (DynamicObject applyBill : applyBills) {
            if (applyBill != null && !STATUS_FINISHED.equals(applyBill.getString(KEY_STATUS))) {
                applyBill.set(KEY_STATUS, STATUS_FINISHED);
                pendingBills.add(applyBill);
            }
        }
        if (pendingBills.isEmpty()) {
            return;
        }
        SaveServiceHelper.update(pendingBills.toArray(new DynamicObject[0]));
        logger.info(String.format("消毒记录单[%s]已完成全部步骤，已将[%s]张人员申请单置为已完成消毒",
                dbRecord.getPkValue(), pendingBills.size()));
    }

    /**
     * 查找步骤分录中消毒状态为进行中的行（取分录顺序中的第一行），不存在时返回 null
     *
     * @param stepRows 步骤分录
     * @return 进行中的步骤行
     */
    private DynamicObject findProcessingRow(DynamicObjectCollection stepRows) {
        int index = indexOfProcessingRow(stepRows);
        return index < 0 ? null : stepRows.get(index);
    }

    /**
     * 查找步骤分录中消毒状态为进行中的行下标，不存在时返回 -1
     *
     * @param stepRows 步骤分录
     * @return 进行中的步骤行下标
     */
    private int indexOfProcessingRow(DynamicObjectCollection stepRows) {
        if (stepRows == null) {
            return -1;
        }
        for (int i = 0; i < stepRows.size(); i++) {
            DynamicObject row = stepRows.get(i);
            if (row != null && STATUS_PROCESSING.equals(row.getString(FIELD_STEP_STATUS))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 判断消毒照片是否为空：图片字段值为空、空白字符串或空集合时视为未上传
     *
     * @param photo 消毒照片字段值
     * @return 是否为空
     */
    private boolean isPhotoEmpty(Object photo) {
        if (photo == null) {
            return true;
        }
        if (photo instanceof CharSequence) {
            return StringUtils.isBlank(photo.toString());
        }
        if (photo instanceof Collection) {
            return ((Collection<?>) photo).isEmpty();
        }
        if (photo instanceof Map) {
            return ((Map<?, ?>) photo).isEmpty();
        }
        return StringUtils.isBlank(String.valueOf(photo));
    }

    /**
     * 取消操作并提示指定资源键对应的信息
     */
    private void cancelOperation(BeforeOperationArgs e, String resKey) {
        e.setCancel(true);
        e.setCancelMessage(ResManager.loadKDString("单据正在处理中，请稍后再试", resKey, RES_MODULE));
    }

    /**
     * 释放本次操作持有的全部分布式锁（幂等）
     */
    private void releaseFinishLocks() {
        for (DLock finishLock : finishLocks) {
            finishLock.unlock();
        }
        finishLocks.clear();
    }
}
