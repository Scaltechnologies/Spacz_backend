package com.spacz.studyhall.incharge;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Where an incharge may work: a whole study hall (floorId null) or one floor of it. */
@Entity
@Table(name = "incharge_assignments")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InchargeAssignment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "incharge_id", nullable = false, updatable = false)
    private Incharge incharge;

    @Column(name = "study_hall_id", nullable = false, updatable = false)
    private Long studyHallId;

    /** null = the whole hall. */
    @Column(name = "floor_id", updatable = false)
    private Long floorId;

    public static InchargeAssignment of(Incharge incharge, Long studyHallId, Long floorId) {
        InchargeAssignment a = new InchargeAssignment();
        a.incharge = incharge;
        a.studyHallId = studyHallId;
        a.floorId = floorId;
        return a;
    }
}
