package kdec.ierp8.showcloud.showapp.plugin.operate;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.ExtendedDataEntity;
import kd.bos.entity.plugin.AbstractOperationServicePlugIn;
import kd.bos.entity.plugin.AddValidatorsEventArgs;
import kd.bos.entity.plugin.PreparePropertysEventArgs;
import kd.bos.entity.validate.AbstractValidator;

import java.util.List;

/**
 * 费用申请单保存操作插件：校验单据体（费用申请明细）至少包含一条数据行，
 * 行为空时以错误消息拦截保存。
 */
public class ExpenseApplySaveOp extends AbstractOperationServicePlugIn {

    /** 费用申请单单据体（费用申请明细）集合属性 */
    private static final String ENTRY_COLLECTION = "kdec_e_a_expenseapplye";
    /** 多语言资源所属模块 */
    private static final String RES_MODULE = "kdec_showapp";

    @Override
    public void onPreparePropertys(PreparePropertysEventArgs e) {
        super.onPreparePropertys(e);
        List<String> fieldKeys = e.getFieldKeys();
        fieldKeys.add(ENTRY_COLLECTION);
    }

    @Override
    public void onAddValidators(AddValidatorsEventArgs e) {
        super.onAddValidators(e);
        // 匿名校验器：字段已在插件级 onPreparePropertys 中声明
        e.addValidator(new AbstractValidator() {
            @Override
            public void validate() {
                for (ExtendedDataEntity entity : this.getDataEntities()) {
                    DynamicObject dataEntity = entity.getDataEntity();
                    DynamicObjectCollection entries =
                            dataEntity.getDynamicObjectCollection(ENTRY_COLLECTION);
                    if (entries.isEmpty()) {
                        this.addErrorMessage(entity, ResManager.loadKDString("单据体的数据行不能为空，请至少录入一条费用申请明细",
                                "ExpenseApplySaveOp_0", RES_MODULE));
                    }
                }
            }
        });
    }
}
