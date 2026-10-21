package com.travel.planning.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/** BX-2：行程手动编辑请求体（A-7 骨架照誊）。 */
public record ItineraryContentEditRequest(
        @NotNull @Valid EditableContent content,      // routePlan.days + budgetEstimate 全量
        boolean confirmedOverlap) {                    // 同日重叠二次确认标志（false 且有重叠→40910）

    public record EditableContent(
            @NotNull @Valid EditableRoutePlan routePlan,
            @NotNull @Valid EditableBudget budgetEstimate) {}

    public record EditableRoutePlan(@NotEmpty List<EditableDay> days) {}

    /** 空天=attractions 空列表合法（用户需求：增加一条空行程的天数）。 */
    public record EditableDay(
            Integer day, String date, String summary,
            List<EditableAttraction> attractions,
            String transportMode, String hotelSuggestion) {}

    public record EditableAttraction(
            @NotBlank String name, String timeSlot, Double cost, String notes) {}

    public record EditableBudget(
            Double ticketCost, Double mealCost, Double transportCost,
            Double hotelCost, Double otherCost, String currency, String notes) {}  // total 由服务端重算
}
