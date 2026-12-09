/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.schedule;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.util.function.IntConsumer;

/*************************************************************************************************/
/******************* Exact non-negative quantities for coordinated scheduling ********************/
/*************************************************************************************************/

final class ExactFraction implements Comparable<ExactFraction>
{
  static final ExactFraction ZERO = new ExactFraction( BigInteger.ZERO, BigInteger.ONE ); // no capacity or work
  static final ExactFraction ONE  = new ExactFraction( BigInteger.ONE, BigInteger.ONE );  // full unit or millisecond

  private final BigInteger   m_numerator;                                                 // reduced numerator
  private final BigInteger   m_denominator;                                               // positive reduced denominator

  /***************************************** constructor *****************************************/
  private ExactFraction( BigInteger numerator, BigInteger denominator )
  {
    // reduce each result so equivalent interval splits do not accumulate redundant factors
    if ( numerator.signum() < 0 || denominator.signum() <= 0 )
      throw new ArithmeticException( "Expected a non-negative fraction with a positive denominator" );
    BigInteger divisor = numerator.gcd( denominator );
    m_numerator = numerator.divide( divisor );
    m_denominator = denominator.divide( divisor );
  }

  /********************************************* of **********************************************/
  static ExactFraction of( long numerator, long denominator )
  {
    // convert integral input directly without passing through a binary floating-point quantity
    return new ExactFraction( BigInteger.valueOf( numerator ), BigInteger.valueOf( denominator ) );
  }

  /******************************************* decimal *******************************************/
  static ExactFraction decimal( double quantity )
  {
    // recover the entered decimal quantity from the assignment
    BigDecimal value = BigDecimal.valueOf( quantity );
    return value.scale() <= 0 ? new ExactFraction( value.toBigIntegerExact(), BigInteger.ONE )
        : new ExactFraction( value.unscaledValue(), BigInteger.TEN.pow( value.scale() ) );
  }

  /******************************************* isZero ********************************************/
  boolean isZero()
  {
    // recognise zero without performing fraction arithmetic
    return m_numerator.signum() == 0;
  }

  /********************************************* add *********************************************/
  ExactFraction add( ExactFraction other )
  {
    // add quantities without rounding either operand
    if ( isZero() )
      return other;
    if ( other.isZero() )
      return this;
    if ( m_denominator.equals( other.m_denominator ) )
      return new ExactFraction( m_numerator.add( other.m_numerator ), m_denominator );
    return new ExactFraction(
        m_numerator.multiply( other.m_denominator ).add( other.m_numerator.multiply( m_denominator ) ),
        m_denominator.multiply( other.m_denominator ) );
  }

  /******************************************* subtract ******************************************/
  ExactFraction subtract( ExactFraction other )
  {
    // preserve the exact remainder of a work target or capacity
    if ( other.isZero() )
      return this;
    if ( m_denominator.equals( other.m_denominator ) )
      return new ExactFraction( m_numerator.subtract( other.m_numerator ), m_denominator );
    return new ExactFraction(
        m_numerator.multiply( other.m_denominator ).subtract( other.m_numerator.multiply( m_denominator ) ),
        m_denominator.multiply( other.m_denominator ) );
  }

  /******************************************* multiply ******************************************/
  ExactFraction multiply( long factor )
  {
    // convert an interval's rate to work without losing fractional resource-milliseconds
    return new ExactFraction( m_numerator.multiply( BigInteger.valueOf( factor ) ), m_denominator );
  }

  /******************************************* multiply ******************************************/
  ExactFraction multiply( ExactFraction other )
  {
    // apply the same exact productive fraction to every grant at task completion
    return new ExactFraction( m_numerator.multiply( other.m_numerator ),
        m_denominator.multiply( other.m_denominator ) );
  }

  /******************************************** divide *******************************************/
  ExactFraction divide( long divisor )
  {
    // split capacity equally without rounding shares
    return new ExactFraction( m_numerator, m_denominator.multiply( BigInteger.valueOf( divisor ) ) );
  }

  /******************************************** divide *******************************************/
  ExactFraction divide( ExactFraction other )
  {
    // express the remaining work as a fraction of the current interval rate
    return new ExactFraction( m_numerator.multiply( other.m_denominator ),
        m_denominator.multiply( other.m_numerator ) );
  }

  /*************************************** wholeAndRemainder *************************************/
  BigInteger[] wholeAndRemainder()
  {
    // distinguish an exact millisecond from any positive fractional remainder
    return m_numerator.divideAndRemainder( m_denominator );
  }

  /******************************************** compareTo ****************************************/
  @Override
  public int compareTo( ExactFraction other )
  {
    // compare rational values without projecting them into result precision
    if ( m_denominator.equals( other.m_denominator ) )
      return m_numerator.compareTo( other.m_numerator );
    return m_numerator.multiply( other.m_denominator ).compareTo( other.m_numerator.multiply( m_denominator ) );
  }

  /********************************************** min ********************************************/
  ExactFraction min( ExactFraction other )
  {
    // apply the tighter of two allocation limits
    return compareTo( other ) <= 0 ? this : other;
  }

  /******************************************* doubleValue ****************************************/
  double doubleValue()
  {
    // convert only at the allocation-store boundary, even when operands exceed double range
    return new BigDecimal( m_numerator ).divide( new BigDecimal( m_denominator ), MathContext.DECIMAL128 )
        .doubleValue();
  }

  /****************************************** reserveWork ****************************************/
  void reserveWork( ExactFraction other, IntConsumer reserve )
  {
    // charge larger exact operands to the same interval budget before multiplication or division
    long words = ( Math.max( m_numerator.bitLength(), m_denominator.bitLength() ) + 63L ) / 64;
    long otherWords = ( Math.max( other.m_numerator.bitLength(), other.m_denominator.bitLength() ) + 63L ) / 64;
    reserve.accept( (int) Math.min( Integer.MAX_VALUE, words * otherWords ) );
  }
}
