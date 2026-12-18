package kdec.ierp8.showcloud.showapp.operate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import kdec.ierp8.showcloud.showapp.common.XdOrgChargeHelper;
import kd.bos.context.RequestContext;
import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.ExtendedDataEntity;
import kd.bos.entity.plugin.AbstractOperationServicePlugIn;
import kd.bos.entity.plugin.AddValidatorsEventArgs;
import kd.bos.entity.plugin.PreparePropertysEventArgs;
import kd.bos.entity.plugin.args.BeginOperationTransactionArgs;
import kd.bos.entity.validate.AbstractValidator;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;

/**
 * 人员申请单审核操作插件（操作编码 audit）
 * <p>
 * 审批合并为一次标准审核操作，不产生“审核中”状态，也不新增自定义领导审批操作。
 * 1. 申请状态（kdec_xd_status）为“已提交”时，校验操作人是申请进入车间（kdec_apply_workshop）的负责人：
 *    负责人判定统一调用集中封装的 {@link XdOrgChargeHelper#isInCharge(long, long)}；
 *    不是负责人时提示“你不是申请进入车间的负责人，没有权限审批！”并取消审核；
 * 2. 其他申请状态不允许审核，提示“当前单据状态不允许审核”并取消操作；
 * 3. 校验通过后，在操作事务内将申请状态置为“已审核”。
 * 插件不读写模板单据状态 billstatus，该字段由标准审核操作自行维护。
 * </p>
 */
public class XdApplyAuditOpPlugin extends AbstractOperationServicePlugIn {

    private static final Log logger = LogFactory.getLog(XdApplyAuditOpPlugin.class);

    /** 申请进入车间 */
    private static final String FIELD_APPLY_WORKSHOP = "kdec_apply_workshop";
    /** 申请状态（下拉） */
    private static final String KEY_STATUS = "kdec_xd_status";

    /** 申请状态：已提交 */
    private static final String STATUS_SUBMITTED = "submitted";
    /** 申请状态：已审核 */
    private static final String STATUS_AUDITED = "audited";

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_STATUS_NOT_ALLOWED = "XdApplyAuditOpPlugin_0";
    private static final String RES_NOT_IN_CHARGE = "XdApplyAuditOpPlugin_1";

    /**
     * 声明操作数据包需要加载的字段：申请状态、申请进入车间
     */
    @Override
    public void onPreparePropertys(PreparePropertysEventArgs e) {
        super.onPreparePropertys(e);
        List<String> fieldKeys = e.getFieldKeys();
        fieldKeys.add(KEY_STATUS);
        fieldKeys.add(FIELD_APPLY_WORKSHOP);
    }

    /**
     * 注册校验器：仅“已提交”的申请单允许审核，且操作人必须是申请进入车间的负责人，否则取消审核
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
                    logger.warn("未获取到当前登录用户，人员申请单审核按非负责人处理");
                }
                // 负责人判定结果按车间内码缓存，同一车间只查询一次，避免循环内重复访问数据库
                Map<Long, Boolean> chargeCache = new HashMap<>(4);
                for (ExtendedDataEntity entity : getDataEntities()) {
                    DynamicObject dataEntity = entity.getDataEntity();
                    if (dataEntity == null) {
                        continue;
                    }
                    // 规则校验：只有“已提交”的申请单允许审核
                    if (!STATUS_SUBMITTED.equals(dataEntity.getString(KEY_STATUS))) {
                        addErrorMessage(entity, ResManager.loadKDString("当前单据状态不允许审核",
                                RES_STATUS_NOT_ALLOWED, RES_MODULE));
                        continue;
                    }
                    long workshopId = getWorkshopId(dataEntity);
                    Boolean inCharge = chargeCache.get(workshopId);
                    if (inCharge == null) {
                        inCharge = XdOrgChargeHelper.isInCharge(userId, workshopId);
                        chargeCache.put(workshopId, inCharge);
                    }
                    if (!inCharge) {
                        addErrorMessage(entity, ResManager.loadKDString("你不是申请进入车间的负责人，没有权限审批！",
                                RES_NOT_IN_CHARGE, RES_MODULE));
                    } else if (logger.isDebugEnabled()) {
                        logger.debug(String.format("人员申请单[%s]负责人校验通过，允许审核",
                                dataEntity.getPkValue()));
                    }
                }
            }
        });
    }

    /**
     * 事务内处理：校验通过后将申请状态置为“已审核”，随审核操作的数据包一并保存
     */
    @Override
    public void beginOperationTransaction(BeginOperationTransactionArgs e) {
        super.beginOperationTransaction(e);
        DynamicObject[] dataEntities = e.getDataEntities();
        if (dataEntities == null || dataEntities.length == 0) {
            return;
        }
        for (DynamicObject dataEntity : dataEntities) {
            if (dataEntity == null) {
                continue;
            }
            // 仅“已提交”的申请单流转为“已审核”，其他状态保持不变
            if (STATUS_SUBMITTED.equals(dataEntity.getString(KEY_STATUS))) {
                dataEntity.set(KEY_STATUS, STATUS_AUDITED);
            }
        }
    }

    /**
     * 读取申请进入车间的组织内码；未选择车间时返回 0
     *
     * @param dataEntity 申请单数据包
     * @return 车间组织内码
     */
    private long getWorkshopId(DynamicObject dataEntity) {
        DynamicObject workshop = dataEntity.getDynamicObject(FIELD_APPLY_WORKSHOP);
        if (workshop == null) {
            return 0L;
        }
        Object pkValue = workshop.getPkValue();
        if (pkValue instanceof Number) {
            return ((Number) pkValue).longValue();
        }
        return 0L;
    }
}
