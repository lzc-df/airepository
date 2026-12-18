package kdec.ierp8.showcloud.showapp.operate;

import java.util.Date;
import java.util.List;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.ExtendedDataEntity;
import kd.bos.entity.plugin.AbstractOperationServicePlugIn;
import kd.bos.entity.plugin.AddValidatorsEventArgs;
import kd.bos.entity.plugin.PreparePropertysEventArgs;
import kd.bos.entity.validate.AbstractValidator;
import kd.bos.servicehelper.TimeServiceHelper;

/**
 * 人员申请单保存操作插件（操作：save）
 * 校验申请进入时间不早于今天：申请进入日期早于当前日期时，校验不通过，
 * 提示“申请进入时间不能早于今天”并取消保存。
 */
public class XdApplySaveOpPlugin extends AbstractOperationServicePlugIn {

    private static final String FIELD_APPLY_DATE = "kdec_apply_date";

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_APPLY_DATE_BEFORE_TODAY = "XdApplySaveOpPlugin_0";

    /**
     * 声明校验逻辑依赖的字段，确保数据包中包含申请进入时间
     */
    @Override
    public void onPreparePropertys(PreparePropertysEventArgs e) {
        super.onPreparePropertys(e);
        List<String> fieldKeys = e.getFieldKeys();
        fieldKeys.add(FIELD_APPLY_DATE);
    }

    /**
     * 注册申请进入时间校验器：申请进入日期早于今天时校验不通过，保存被取消
     */
    @Override
    public void onAddValidators(AddValidatorsEventArgs e) {
        super.onAddValidators(e);
        e.addValidator(new AbstractValidator() {
            @Override
            public void validate() {
                String today = TimeServiceHelper.formatDate(TimeServiceHelper.now());
                for (ExtendedDataEntity extendedDataEntity : this.getDataEntities()) {
                    DynamicObject dataEntity = extendedDataEntity.getDataEntity();
                    Date applyDate = (Date) dataEntity.get(FIELD_APPLY_DATE);
                    // 必录校验由系统必录校验器负责，此处仅校验已填写的申请进入时间
                    if (applyDate == null) {
                        continue;
                    }
                    String applyDay = TimeServiceHelper.formatDate(applyDate);
                    if (applyDay.compareTo(today) < 0) {
                        this.addErrorMessage(extendedDataEntity,
                                ResManager.loadKDString("申请进入时间不能早于今天", RES_APPLY_DATE_BEFORE_TODAY, RES_MODULE));
                    }
                }
            }
        });
    }
}
