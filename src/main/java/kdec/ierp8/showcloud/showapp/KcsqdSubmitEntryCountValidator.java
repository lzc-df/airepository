package kdec.ierp8.showcloud.showapp;

import java.util.List;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.ExtendedDataEntity;
import kd.bos.entity.plugin.AbstractOperationServicePlugIn;
import kd.bos.entity.plugin.AddValidatorsEventArgs;
import kd.bos.entity.plugin.PreparePropertysEventArgs;
import kd.bos.entity.validate.AbstractValidator;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;

/**
 * 库存申请单提交操作插件（操作编码 submit）
 * 提交前校验物料明细分录（kdec_kcsqd_wlmx）：
 * 1. 分录没有任何行时，提示“物料明细至少一行，请先录入领用物料”并取消提交；
 * 2. 分录存在未选择物料（kdec_wl）的行时，提示“物料明细存在未选择物料的行，请补全后再提交”并取消提交。
 * 仅校验分录内容，不改写任何字段；单据状态流转由平台提交操作自身维护。
 */
public class KcsqdSubmitEntryCountValidator extends AbstractOperationServicePlugIn {

    private static final Log logger = LogFactory.getLog(KcsqdSubmitEntryCountValidator.class);

    /** 物料明细分录 */
    private static final String ENTRY_MATERIAL = "kdec_kcsqd_wlmx";
    /** 分录物料字段 */
    private static final String FIELD_MATERIAL = "kdec_wl";

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_ENTRY_EMPTY = "KcsqdSubmitEntryCountValidator_0";
    private static final String RES_MATERIAL_EMPTY = "KcsqdSubmitEntryCountValidator_1";

    /**
     * 声明操作数据包需要加载的字段：物料明细分录集合及分录物料字段
     */
    @Override
    public void onPreparePropertys(PreparePropertysEventArgs e) {
        super.onPreparePropertys(e);
        List<String> fieldKeys = e.getFieldKeys();
        fieldKeys.add(ENTRY_MATERIAL);
        fieldKeys.add(ENTRY_MATERIAL + "." + FIELD_MATERIAL);
    }

    /**
     * 注册校验器：物料明细分录没有任何行时，取消提交并提示
     */
    @Override
    public void onAddValidators(AddValidatorsEventArgs e) {
        super.onAddValidators(e);
        // 匿名校验器：分录集合已在插件级 onPreparePropertys 中声明
        e.addValidator(new AbstractValidator() {
            @Override
            public void validate() {
                int checkedCount = 0;
                int emptyCount = 0;
                for (ExtendedDataEntity entity : getDataEntities()) {
                    DynamicObject dataEntity = entity.getDataEntity();
                    if (dataEntity == null) {
                        continue;
                    }
                    checkedCount++;
                    DynamicObjectCollection materialRows = dataEntity.getDynamicObjectCollection(ENTRY_MATERIAL);
                    int rowCount = materialRows == null ? 0 : materialRows.size();
                    if (rowCount == 0) {
                        emptyCount++;
                        addErrorMessage(entity, ResManager.loadKDString("物料明细至少一行，请先录入领用物料",
                                RES_ENTRY_EMPTY, RES_MODULE));
                        continue;
                    }
                    if (hasEmptyMaterial(materialRows)) {
                        emptyCount++;
                        addErrorMessage(entity, ResManager.loadKDString("物料明细存在未选择物料的行，请补全后再提交",
                                RES_MATERIAL_EMPTY, RES_MODULE));
                    }
                }
                if (logger.isDebugEnabled()) {
                    logger.debug(String.format("库存申请单提交分录校验：共校验 %s 张，校验未通过 %s 张",
                            checkedCount, emptyCount));
                }
            }
        });
    }

    /**
     * 判断物料明细分录是否存在未选择物料的行
     *
     * @param materialRows 物料明细分录行集合
     * @return 存在未选择物料的行时返回 true
     */
    private boolean hasEmptyMaterial(DynamicObjectCollection materialRows) {
        for (DynamicObject row : materialRows) {
            if (row == null || row.getDynamicObject(FIELD_MATERIAL) == null) {
                return true;
            }
        }
        return false;
    }
}
